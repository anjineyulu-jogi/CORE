package com.core.app.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class DocumentHistoryRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var repository: DocumentHistoryRepository

    @Before
    fun setup() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "doc_history_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        repository = DocumentHistoryRepository(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testInitiallyEmpty() {
        assertTrue(repository.records.value.isEmpty())
    }

    @Test
    fun testRecordDocumentAddsEntry() = runBlocking {
        repository.recordDocument(
            id = "content://docs/1",
            displayName = "Quarterly_Report.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 20480L
        )

        val records = repository.records.value
        assertEquals(1, records.size)
        assertEquals("Quarterly_Report.docx", records[0].displayName)
        assertEquals("content://docs/1", records[0].id)
    }

    @Test
    fun testRecordDocumentStrictDeduplication() = runBlocking {
        // Record document X on day 1
        repository.recordDocument(
            id = "content://docs/1",
            displayName = "Contract.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 15000L
        )

        // Record another document Y
        repository.recordDocument(
            id = "content://docs/2",
            displayName = "Notes.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 5000L
        )

        assertEquals(2, repository.records.value.size)
        assertEquals("Notes.docx", repository.records.value[0].displayName)

        // Re-open document X on day 2
        Thread.sleep(10)
        repository.recordDocument(
            id = "content://docs/1",
            displayName = "Contract.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 15000L
        )

        val recordsAfter = repository.records.value
        // Must NOT have 3 items! Must strictly remain 2 items!
        assertEquals(2, recordsAfter.size)
        // Contract.docx must now be at the very top (index 0)
        assertEquals("Contract.docx", recordsAfter[0].displayName)
        assertEquals("Notes.docx", recordsAfter[1].displayName)
    }

    @Test
    fun testPersistenceAcrossRepositoryReload() = runBlocking {
        repository.recordDocument(
            id = "asset://sample_document.docx",
            displayName = "sample_document.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 0L,
            isAsset = true,
            assetName = "sample_document.docx"
        )

        // Create new instance pointing to same dir
        val reloadedRepo = DocumentHistoryRepository(tempDir)
        assertEquals(1, reloadedRepo.records.value.size)
        val loaded = reloadedRepo.records.value[0]
        assertEquals("sample_document.docx", loaded.displayName)
        assertTrue(loaded.isAsset)
    }

    @Test
    fun testRemoveRecord() = runBlocking {
        repository.recordDocument(
            id = "content://docs/1",
            displayName = "Doc1.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 100L
        )
        repository.recordDocument(
            id = "content://docs/2",
            displayName = "Doc2.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 200L
        )

        repository.removeRecord("content://docs/1")
        assertEquals(1, repository.records.value.size)
        assertEquals("Doc2.docx", repository.records.value[0].displayName)
    }

    @Test
    fun testLocalFilePathPersistenceAndFileCleanup() = runBlocking {
        val dummyFile = File(tempDir, "cached_document.docx").apply {
            writeText("dummy content")
        }
        assertTrue(dummyFile.exists())

        repository.recordDocument(
            id = "content://external/doc123",
            displayName = "CachedDoc.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = dummyFile.length(),
            isAsset = false,
            localFilePath = dummyFile.absolutePath
        )

        // Verify loaded properly
        assertEquals(1, repository.records.value.size)
        assertEquals(dummyFile.absolutePath, repository.records.value[0].localFilePath)

        // Verify persistence across repository reload
        val reloaded = DocumentHistoryRepository(tempDir)
        assertEquals(dummyFile.absolutePath, reloaded.records.value[0].localFilePath)

        // Remove record should delete the underlying file
        reloaded.removeRecord("content://external/doc123")
        assertEquals(0, reloaded.records.value.size)
        assertTrue(!dummyFile.exists())
    }
}
