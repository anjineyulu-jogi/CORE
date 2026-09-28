package com.core.app.crash

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * High-reliability Crash & Bug Reporting service backed by Firebase Firestore.
 * Features:
 * 1. Immediate disk persistence to prevent data loss on sudden process termination.
 * 2. Asynchronous upload with automatic retry for offline/intermittent network conditions.
 * 3. Support for both uncaught crashes and user-submitted in-app bug reports.
 */
object FirebaseCrashReporter {

    private const val TAG = "FirebaseCrashReporter"
    private const val FIREBASE_PROJECT_ID = "core-reader-app-2026"
    private const val CRASH_REPORTS_DIR = "crash_reports"

    private fun getCrashReportsDir(context: Context): File {
        return File(context.filesDir, CRASH_REPORTS_DIR).apply { mkdirs() }
    }

    /**
     * Builds a structured [CrashReport] from an unhandled exception or bug report.
     */
    fun createReport(
        context: Context,
        throwable: Throwable? = null,
        userNotes: String? = null,
        userContact: String? = null,
        screenContext: String = "App",
        isManualReport: Boolean = false
    ): CrashReport {
        val packageInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        } catch (_: Exception) {
            null
        }

        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        actManager?.getMemoryInfo(memoryInfo)

        val stackTrace = throwable?.let {
            val sw = StringWriter()
            it.printStackTrace(PrintWriter(sw))
            sw.toString()
        } ?: (userNotes ?: "User submitted bug report")

        var rootCause = throwable
        while (rootCause?.cause != null && rootCause.cause !== rootCause) {
            rootCause = rootCause.cause
        }

        return CrashReport(
            exceptionType = throwable?.javaClass?.name ?: if (isManualReport) "UserBugReport" else "CrashReport",
            message = throwable?.message ?: (userNotes ?: "No message provided"),
            stackTrace = stackTrace,
            rootCause = rootCause?.let { "${it.javaClass.name}: ${it.message}" } ?: "N/A",
            appVersionName = packageInfo?.versionName ?: "1.0.0",
            appVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo?.longVersionCode ?: 1L
            } else {
                @Suppress("DEPRECATION")
                packageInfo?.versionCode?.toLong() ?: 1L
            },
            deviceModel = Build.MODEL ?: "Unknown",
            deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
            androidSdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE ?: "Unknown",
            availableRamBytes = memoryInfo.availMem,
            totalRamBytes = memoryInfo.totalMem,
            isLowMemory = memoryInfo.lowMemory,
            threadName = Thread.currentThread().name,
            screenContext = screenContext,
            isManualReport = isManualReport,
            userNotes = userNotes,
            userContact = userContact
        )
    }

    /**
     * Persists report immediately to local storage.
     */
    fun saveReportToDisk(context: Context, report: CrashReport): File {
        val file = File(getCrashReportsDir(context), "crash_${report.id}.json")
        file.writeText(report.toJson().toString())
        Log.i(TAG, "Saved crash report locally to: ${file.absolutePath}")
        return file
    }

    /**
     * Uploads a report to Firebase Firestore REST API.
     * Returns true if successfully delivered (HTTP 200).
     */
    suspend fun uploadReportToFirebase(report: CrashReport): Boolean = withContext(Dispatchers.IO) {
        val collection = if (report.isManualReport) "bug_reports" else "crash_reports"
        val endpoint = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/(default)/documents/$collection?documentId=${report.id}"

        var connection: HttpURLConnection? = null
        try {
            val url = URL(endpoint)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }

            val firestorePayload = report.toFirestoreJson().toString()
            OutputStreamWriter(connection.outputStream, "UTF-8").use { writer ->
                writer.write(firestorePayload)
                writer.flush()
            }

            val responseCode = connection.responseCode
            if (responseCode in 200..299) {
                Log.i(TAG, "Successfully uploaded ${report.id} to Firebase Firestore ($collection). HTTP $responseCode")
                true
            } else {
                val errorStream = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Log.w(TAG, "Firebase Firestore upload failed. HTTP $responseCode: $errorStream")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Network exception uploading crash report to Firebase: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Synchronous send for unhandled crash right before process termination.
     * Uses a short timeout (2.5s) to avoid Android ANR dialog.
     */
    fun uploadReportSynchronous(report: CrashReport): Boolean {
        val collection = if (report.isManualReport) "bug_reports" else "crash_reports"
        val endpoint = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/(default)/documents/$collection?documentId=${report.id}"

        var connection: HttpURLConnection? = null
        return try {
            val url = URL(endpoint)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 2500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }

            val firestorePayload = report.toFirestoreJson().toString()
            OutputStreamWriter(connection.outputStream, "UTF-8").use { writer ->
                writer.write(firestorePayload)
                writer.flush()
            }

            val code = connection.responseCode
            code in 200..299
        } catch (_: Throwable) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Scans local disk and uploads any pending crash reports.
     * Deletes successfully uploaded files to keep sandbox storage clean.
     */
    suspend fun uploadPendingReports(context: Context) = withContext(Dispatchers.IO) {
        val dir = getCrashReportsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") && f.name.endsWith(".json") }
            ?: return@withContext

        for (file in files) {
            try {
                val json = JSONObject(file.readText())
                val report = CrashReport.fromJson(json)
                val success = uploadReportToFirebase(report)
                if (success) {
                    file.delete()
                    Log.i(TAG, "Pending report ${file.name} uploaded and cleared.")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse/upload pending crash file ${file.name}: ${e.message}")
            }
        }
    }
}
