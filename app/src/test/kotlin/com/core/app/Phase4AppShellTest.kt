package com.core.app

import com.core.app.data.BookmarkRepository
import com.core.app.data.DocumentHistoryRepository
import com.core.app.data.LibraryCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class Phase4AppShellTest {

    private lateinit var tempDir: File
    private lateinit var libraryDocsDir: File

    @Before
    fun setup() {
        tempDir = File(
            System.getProperty("java.io.tmpdir"),
            "phase4_app_shell_test_${System.nanoTime()}"
        ).apply { mkdirs() }
        libraryDocsDir = File(tempDir, LibraryCacheManager.LIBRARY_DOCS_DIR_NAME).apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `deterministic cache filename is stable per uri and size and sanitizes extensions`() {
        val name1 = LibraryCacheManager.deterministicFileName(
            uriOrSource = "content://media/external/file/42",
            sizeBytes = 1024L,
            displayName = "massive_dataset.CSV"
        )
        val name2 = LibraryCacheManager.deterministicFileName(
            uriOrSource = "content://media/external/file/42",
            sizeBytes = 1024L,
            displayName = "massive_dataset.CSV"
        )
        val differentSize = LibraryCacheManager.deterministicFileName(
            uriOrSource = "content://media/external/file/42",
            sizeBytes = 2048L,
            displayName = "massive_dataset.CSV"
        )
        val differentUri = LibraryCacheManager.deterministicFileName(
            uriOrSource = "content://media/external/file/99",
            sizeBytes = 1024L,
            displayName = "massive_dataset.CSV"
        )

        assertEquals(name1, name2)
        assertTrue(name1.startsWith("doc_"))
        assertTrue(name1.endsWith(".csv"))
        assertNotEquals(name1, differentSize)
        assertNotEquals(name1, differentUri)
    }

    @Test
    fun `lru quota evicts oldest unpinned files while preserving pinned and protected files`() {
        val oldestPinned = File(libraryDocsDir, "doc_pinned.pdf").apply {
            writeBytes(ByteArray(40))
            setLastModified(1_000L)
        }
        val oldUnpinned = File(libraryDocsDir, "doc_old.csv").apply {
            writeBytes(ByteArray(40))
            setLastModified(2_000L)
        }
        val midUnpinned = File(libraryDocsDir, "doc_mid.docx").apply {
            writeBytes(ByteArray(40))
            setLastModified(3_000L)
        }
        val protectedNewest = File(libraryDocsDir, "doc_protected.xlsx").apply {
            writeBytes(ByteArray(40))
            setLastModified(4_000L)
        }

        // Total = 160 bytes, max = 90 bytes -> must evict oldUnpinned & midUnpinned (80 left <= 90),
        // skipping oldestPinned even though it is oldest.
        val evicted = LibraryCacheManager.enforceLruQuota(
            cacheDir = libraryDocsDir,
            maxBytes = 90L,
            pinnedCanonicalPaths = setOf(oldestPinned.canonicalPath),
            protectedFile = protectedNewest
        )

        assertEquals(setOf(oldUnpinned.name, midUnpinned.name), evicted.map { it.name }.toSet())
        assertTrue(oldestPinned.exists())
        assertFalse(oldUnpinned.exists())
        assertFalse(midUnpinned.exists())
        assertTrue(protectedNewest.exists())
    }

    @Test
    fun `owned cache path check rejects traversal and metadata json files`() {
        val ownedDoc = File(libraryDocsDir, "doc_valid.pdf").apply { writeText("pdf") }
        val outsideDir = File(tempDir.parentFile, "outside_${System.nanoTime()}.pdf").apply { writeText("ext") }
        val traversal = File(libraryDocsDir, "../outside_${System.nanoTime()}.pdf")
        val historyJson = File(tempDir, "library_history.json").apply { writeText("[]") }

        try {
            assertTrue(LibraryCacheManager.isOwnedCacheFile(tempDir, ownedDoc))
            assertFalse(LibraryCacheManager.isOwnedCacheFile(tempDir, outsideDir))
            assertFalse(LibraryCacheManager.isOwnedCacheFile(tempDir, traversal))
            assertFalse(LibraryCacheManager.isOwnedCacheFile(tempDir, historyJson))
        } finally {
            outsideDir.delete()
        }
    }

    @Test
    fun `removeRecord and clearAll cascade delete owned cache files and associated bookmarks`() = runBlocking {
        val bookmarkRepo = BookmarkRepository(tempDir)
        val historyRepo = DocumentHistoryRepository(tempDir, bookmarkRepo)

        val cachedA = File(libraryDocsDir, "doc_a.csv").apply { writeText("a,b\n1,2") }
        val cachedB = File(libraryDocsDir, "doc_b.pdf").apply { writeText("pdf-data") }
        val outsideDir = File(tempDir.parentFile, "external_unowned_${System.nanoTime()}.txt").apply {
            writeText("keep me")
        }

        try {
            historyRepo.recordDocument(
                id = "content://doc/a",
                displayName = "Report.csv",
                mimeType = "text/csv",
                sizeBytes = cachedA.length(),
                localFilePath = cachedA.absolutePath
            )
            historyRepo.recordDocument(
                id = "content://doc/b",
                displayName = "Report.pdf",
                mimeType = "application/pdf",
                sizeBytes = cachedB.length(),
                localFilePath = cachedB.absolutePath
            )
            historyRepo.recordDocument(
                id = "content://doc/outside",
                displayName = "External.txt",
                mimeType = "text/plain",
                sizeBytes = outsideDir.length(),
                localFilePath = outsideDir.absolutePath
            )

            bookmarkRepo.addBookmark("content://doc/a", "Report.csv", 3, "Row 3")
            bookmarkRepo.addBookmark("content://doc/b", "Report.pdf", 7, "Page 2")

            // Removing doc A deletes cachedA + doc A's bookmark, leaving doc B & external file intact
            historyRepo.removeRecord("content://doc/a")
            assertFalse(cachedA.exists())
            assertTrue(cachedB.exists())
            assertTrue(bookmarkRepo.getBookmarksForDocument("content://doc/a").isEmpty())
            assertEquals(1, bookmarkRepo.getBookmarksForDocument("content://doc/b").size)

            // Removing external record must NOT delete unowned file outside storageDir
            historyRepo.removeRecord("content://doc/outside")
            assertTrue(outsideDir.exists())

            // clearAll deletes remaining library_docs files and all bookmarks
            historyRepo.clearAll()
            assertTrue(historyRepo.records.value.isEmpty())
            assertFalse(cachedB.exists())
            assertTrue(bookmarkRepo.bookmarks.value.isEmpty())
        } finally {
            outsideDir.delete()
        }
    }

    @Test
    fun `concurrent repository writes do not lose records or bookmarks and async reload restores state`() = runBlocking {
        val bookmarkRepo = BookmarkRepository(tempDir, eagerLoad = false)
        val historyRepo = DocumentHistoryRepository(tempDir, bookmarkRepo, eagerLoad = false)

        val jobs = (1..20).map { idx ->
            async(Dispatchers.IO) {
                historyRepo.recordDocument(
                    id = "content://doc/$idx",
                    displayName = "Doc_$idx.csv",
                    mimeType = "text/csv",
                    sizeBytes = idx * 100L
                )
                bookmarkRepo.addBookmark(
                    documentId = "content://doc/$idx",
                    documentName = "Doc_$idx.csv",
                    nodeIndex = idx,
                    snippet = "Snippet $idx"
                )
            }
        }
        jobs.awaitAll()

        assertEquals(20, historyRepo.records.value.size)
        assertEquals(20, bookmarkRepo.bookmarks.value.size)

        val reloadedBookmarks = BookmarkRepository(tempDir, eagerLoad = false)
        val reloadedHistory = DocumentHistoryRepository(tempDir, reloadedBookmarks, eagerLoad = false)
        reloadedBookmarks.ensureLoaded()
        reloadedHistory.ensureLoaded()

        assertEquals(20, reloadedHistory.records.value.size)
        assertEquals(20, reloadedBookmarks.bookmarks.value.size)
    }
}
