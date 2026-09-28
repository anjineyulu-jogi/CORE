package com.core.app.crash

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportTest {

    @Test
    fun testSerializationAndDeserialization() {
        val original = CrashReport(
            id = "test-uuid-123",
            timestamp = 1774775400000L,
            timestampIso = "2026-09-28T10:30:00Z",
            exceptionType = "java.lang.IllegalArgumentException",
            message = "Key 16 was already used",
            stackTrace = "java.lang.IllegalArgumentException: Key 16 was already used\n\tat androidx.compose...",
            rootCause = "java.lang.IllegalArgumentException: Key 16 was already used",
            appVersionName = "1.0.0",
            appVersionCode = 1L,
            deviceModel = "Pixel 8",
            deviceManufacturer = "Google",
            androidSdkInt = 35,
            androidRelease = "15",
            availableRamBytes = 2000000000L,
            totalRamBytes = 8000000000L,
            isLowMemory = false,
            threadName = "main",
            screenContext = "DocumentViewerScreen",
            isManualReport = false,
            userNotes = null
        )

        val json = original.toJson()
        val restored = CrashReport.fromJson(json)

        assertEquals(original.id, restored.id)
        assertEquals(original.timestamp, restored.timestamp)
        assertEquals(original.timestampIso, restored.timestampIso)
        assertEquals(original.exceptionType, restored.exceptionType)
        assertEquals(original.message, restored.message)
        assertEquals(original.stackTrace, restored.stackTrace)
        assertEquals(original.rootCause, restored.rootCause)
        assertEquals(original.appVersionName, restored.appVersionName)
        assertEquals(original.appVersionCode, restored.appVersionCode)
        assertEquals(original.deviceModel, restored.deviceModel)
        assertEquals(original.deviceManufacturer, restored.deviceManufacturer)
        assertEquals(original.androidSdkInt, restored.androidSdkInt)
        assertEquals(original.androidRelease, restored.androidRelease)
        assertEquals(original.availableRamBytes, restored.availableRamBytes)
        assertEquals(original.totalRamBytes, restored.totalRamBytes)
        assertEquals(original.isLowMemory, restored.isLowMemory)
        assertEquals(original.threadName, restored.threadName)
        assertEquals(original.screenContext, restored.screenContext)
        assertFalse(restored.isManualReport)
    }

    @Test
    fun testFirestoreJsonStructure() {
        val report = CrashReport(
            id = "firestore-uuid-456",
            exceptionType = "NullPointerException",
            message = "Null object",
            stackTrace = "stack trace content",
            rootCause = "Root cause",
            appVersionName = "1.0.0",
            appVersionCode = 1L,
            deviceModel = "Galaxy S24",
            deviceManufacturer = "Samsung",
            androidSdkInt = 34,
            androidRelease = "14",
            availableRamBytes = 1024L,
            totalRamBytes = 4096L,
            isLowMemory = true,
            threadName = "RenderThread",
            screenContext = "Reader",
            isManualReport = true,
            userNotes = "User found a bug",
            userContact = "tester@example.com"
        )

        val firestoreJson = report.toFirestoreJson()
        assertTrue(firestoreJson.has("fields"))

        val fields = firestoreJson.getJSONObject("fields")
        assertEquals("firestore-uuid-456", fields.getJSONObject("id").getString("stringValue"))
        assertEquals("NullPointerException", fields.getJSONObject("exceptionType").getString("stringValue"))
        assertEquals("User found a bug", fields.getJSONObject("userNotes").getString("stringValue"))
        assertEquals("tester@example.com", fields.getJSONObject("userContact").getString("stringValue"))
        assertTrue(fields.getJSONObject("isLowMemory").getBoolean("booleanValue"))
        assertTrue(fields.getJSONObject("isManualReport").getBoolean("booleanValue"))
        assertEquals("Galaxy S24", fields.getJSONObject("deviceModel").getString("stringValue"))
    }
}
