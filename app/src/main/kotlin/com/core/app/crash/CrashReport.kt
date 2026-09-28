package com.core.app.crash

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Structured crash & bug report representation.
 * Serializes to local persistent JSON and Firebase Firestore REST schema.
 */
data class CrashReport(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val timestampIso: String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }.format(Date(timestamp)),
    val exceptionType: String,
    val message: String,
    val stackTrace: String,
    val rootCause: String,
    val appVersionName: String,
    val appVersionCode: Long,
    val deviceModel: String,
    val deviceManufacturer: String,
    val androidSdkInt: Int,
    val androidRelease: String,
    val availableRamBytes: Long,
    val totalRamBytes: Long,
    val isLowMemory: Boolean,
    val threadName: String,
    val screenContext: String = "App",
    val isManualReport: Boolean = false,
    val userNotes: String? = null,
    val userContact: String? = null
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("timestamp", timestamp)
            put("timestampIso", timestampIso)
            put("exceptionType", exceptionType)
            put("message", message)
            put("stackTrace", stackTrace)
            put("rootCause", rootCause)
            put("appVersionName", appVersionName)
            put("appVersionCode", appVersionCode)
            put("deviceModel", deviceModel)
            put("deviceManufacturer", deviceManufacturer)
            put("androidSdkInt", androidSdkInt)
            put("androidRelease", androidRelease)
            put("availableRamBytes", availableRamBytes)
            put("totalRamBytes", totalRamBytes)
            put("isLowMemory", isLowMemory)
            put("threadName", threadName)
            put("screenContext", screenContext)
            put("isManualReport", isManualReport)
            userNotes?.let { put("userNotes", it) }
            userContact?.let { put("userContact", it) }
        }
    }

    /**
     * Converts to Firestore Document fields structure:
     * { "fields": { "fieldName": { "stringValue": "..." }, ... } }
     */
    fun toFirestoreJson(): JSONObject {
        val fields = JSONObject()
        fun putString(k: String, v: String?) {
            fields.put(k, JSONObject().put("stringValue", v ?: ""))
        }
        fun putInteger(k: String, v: Long) {
            fields.put(k, JSONObject().put("integerValue", v.toString()))
        }
        fun putBoolean(k: String, v: Boolean) {
            fields.put(k, JSONObject().put("booleanValue", v))
        }

        putString("id", id)
        putString("timestampIso", timestampIso)
        putInteger("timestamp", timestamp)
        putString("exceptionType", exceptionType)
        putString("message", message)
        putString("stackTrace", stackTrace.take(4000))
        putString("rootCause", rootCause.take(1000))
        putString("appVersionName", appVersionName)
        putInteger("appVersionCode", appVersionCode)
        putString("deviceModel", deviceModel)
        putString("deviceManufacturer", deviceManufacturer)
        putInteger("androidSdkInt", androidSdkInt.toLong())
        putString("androidRelease", androidRelease)
        putInteger("availableRamBytes", availableRamBytes)
        putInteger("totalRamBytes", totalRamBytes)
        putBoolean("isLowMemory", isLowMemory)
        putString("threadName", threadName)
        putString("screenContext", screenContext)
        putBoolean("isManualReport", isManualReport)
        userNotes?.let { putString("userNotes", it) }
        userContact?.let { putString("userContact", it) }

        return JSONObject().put("fields", fields)
    }

    companion object {
        fun fromJson(json: JSONObject): CrashReport {
            return CrashReport(
                id = json.optString("id", UUID.randomUUID().toString()),
                timestamp = json.optLong("timestamp", System.currentTimeMillis()),
                timestampIso = json.optString("timestampIso", ""),
                exceptionType = json.optString("exceptionType", "UnknownException"),
                message = json.optString("message", ""),
                stackTrace = json.optString("stackTrace", ""),
                rootCause = json.optString("rootCause", ""),
                appVersionName = json.optString("appVersionName", "1.0.0"),
                appVersionCode = json.optLong("appVersionCode", 1L),
                deviceModel = json.optString("deviceModel", ""),
                deviceManufacturer = json.optString("deviceManufacturer", ""),
                androidSdkInt = json.optInt("androidSdkInt", 0),
                androidRelease = json.optString("androidRelease", ""),
                availableRamBytes = json.optLong("availableRamBytes", 0L),
                totalRamBytes = json.optLong("totalRamBytes", 0L),
                isLowMemory = json.optBoolean("isLowMemory", false),
                threadName = json.optString("threadName", "main"),
                screenContext = json.optString("screenContext", "App"),
                isManualReport = json.optBoolean("isManualReport", false),
                userNotes = if (json.has("userNotes")) json.optString("userNotes") else null,
                userContact = if (json.has("userContact")) json.optString("userContact") else null
            )
        }
    }
}
