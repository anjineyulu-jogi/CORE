package com.core.app.crash

import android.content.Context
import android.util.Log

/**
 * Global Uncaught Exception Handler that captures all unexpected app crashes,
 * creates detailed diagnostics reports, persists them safely to disk, and
 * dispatches them to Firebase.
 */
class GlobalCrashHandler private constructor(
    private val context: Context,
    private val defaultHandler: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    companion object {
        private const val TAG = "GlobalCrashHandler"
        private var installed = false

        fun install(context: Context) {
            if (installed) return
            val appContext = context.applicationContext
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            val crashHandler = GlobalCrashHandler(appContext, previousHandler)
            Thread.setDefaultUncaughtExceptionHandler(crashHandler)
            installed = true
            Log.i(TAG, "GlobalCrashHandler installed successfully.")
        }
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            Log.e(TAG, "CRASH DETECTED on thread '${thread.name}': ${throwable.message}", throwable)

            // 1. Build comprehensive report
            val report = FirebaseCrashReporter.createReport(
                context = context,
                throwable = throwable,
                screenContext = "AppCrash",
                isManualReport = false
            )

            // 2. Persist to disk immediately (zero data loss guarantee)
            FirebaseCrashReporter.saveReportToDisk(context, report)

            // 3. Attempt rapid upload before process termination
            FirebaseCrashReporter.uploadReportSynchronous(report)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed during crash handling pipeline: ${e.message}", e)
        } finally {
            // 4. Delegate to Android OS default handler to terminate process cleanly
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
