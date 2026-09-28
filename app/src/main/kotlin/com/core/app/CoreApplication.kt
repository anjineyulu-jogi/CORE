package com.core.app

import android.app.Application
import com.core.app.crash.FirebaseCrashReporter
import com.core.app.crash.GlobalCrashHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point for CORE.
 * Initializes the Global Crash Handler and background report syncing on app start.
 */
class CoreApplication : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()

        // 1. Install global uncaught exception crash handler
        GlobalCrashHandler.install(this)

        // 2. Upload any pending offline crash reports to Firebase
        applicationScope.launch {
            FirebaseCrashReporter.uploadPendingReports(this@CoreApplication)
        }
    }
}
