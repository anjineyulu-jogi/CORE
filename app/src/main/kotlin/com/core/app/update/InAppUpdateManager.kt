package com.core.app.update

import android.app.Activity
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface UpdateStatus {
    object Idle : UpdateStatus
    object Checking : UpdateStatus
    data class Available(val availableVersionCode: Int) : UpdateStatus
    object UpToDate : UpdateStatus
    data class Downloading(val progressPercent: Int) : UpdateStatus
    object ReadyToInstall : UpdateStatus
    data class Error(val message: String) : UpdateStatus
}

/**
 * Manages Google Play In-App Updates and seamless updates without requiring users
 * to manually re-download APK files.
 */
class InAppUpdateManager(
    private val context: Context
) {
    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(context)
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private var appUpdateInfo: AppUpdateInfo? = null

    private val installStateListener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
            InstallStatus.DOWNLOADING -> {
                val total = state.totalBytesToDownload()
                val downloaded = state.bytesDownloaded()
                val percent = if (total > 0) ((downloaded * 100) / total).toInt() else 0
                _status.value = UpdateStatus.Downloading(percent)
            }
            InstallStatus.DOWNLOADED -> {
                _status.value = UpdateStatus.ReadyToInstall
            }
            InstallStatus.FAILED -> {
                _status.value = UpdateStatus.Error("Update download failed. Please retry.")
            }
            InstallStatus.CANCELED -> {
                _status.value = UpdateStatus.Idle
            }
            else -> Unit
        }
    }

    init {
        try {
            appUpdateManager.registerListener(installStateListener)
        } catch (_: Exception) {
            // Safe guard against non-GMS environments
        }
    }

    fun checkForUpdates(onComplete: ((UpdateStatus) -> Unit)? = null) {
        _status.value = UpdateStatus.Checking
        checkFirebaseAppDistributionUpdates()
        try {
            appUpdateManager.appUpdateInfo
                .addOnSuccessListener { info ->
                    appUpdateInfo = info
                    val isAvailable = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                    val allowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) || info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)

                    val newStatus = if (isAvailable && allowed) {
                        UpdateStatus.Available(info.availableVersionCode())
                    } else if (info.installStatus() == InstallStatus.DOWNLOADED) {
                        UpdateStatus.ReadyToInstall
                    } else {
                        UpdateStatus.UpToDate
                    }
                    _status.value = newStatus
                    onComplete?.invoke(newStatus)
                }
                .addOnFailureListener { exception ->
                    // In debug/dev builds or offline, gracefully declare up-to-date
                    val fallback = UpdateStatus.UpToDate
                    _status.value = fallback
                    onComplete?.invoke(fallback)
                }
        } catch (e: Exception) {
            val fallback = UpdateStatus.UpToDate
            _status.value = fallback
            onComplete?.invoke(fallback)
        }
    }

    fun startUpdate(activity: Activity) {
        val info = appUpdateInfo ?: return
        try {
            val updateType = if (info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                AppUpdateType.FLEXIBLE
            } else {
                AppUpdateType.IMMEDIATE
            }
            appUpdateManager.startUpdateFlowForResult(
                info,
                activity,
                AppUpdateOptions.newBuilder(updateType).build(),
                REQ_CODE_IN_APP_UPDATE
            )
        } catch (e: Exception) {
            _status.value = UpdateStatus.Error("The update could not start. Try again.")
        }
    }

    fun completeUpdate() {
        try {
            appUpdateManager.completeUpdate()
        } catch (e: Exception) {
            _status.value = UpdateStatus.Error("The update could not be installed. Try again.")
        }
    }

    private fun requestFirebaseAppDistributionUpdateTask(): com.google.android.gms.tasks.Task<*>? {
        val clazz = Class.forName("com.google.firebase.appdistribution.FirebaseAppDistribution")
        val getInstance = clazz.getMethod("getInstance")
        val instance = getInstance.invoke(null) ?: return null
        val updateMethod = clazz.getMethod("updateIfNewReleaseAvailable")
        return updateMethod.invoke(instance) as? com.google.android.gms.tasks.Task<*>
    }

    fun checkFirebaseAppDistributionUpdates() {
        try {
            requestFirebaseAppDistributionUpdateTask()
        } catch (_: Exception) {
            // Gracefully handled in release builds or outside App Distribution test environment
        } catch (_: LinkageError) {
            // Gracefully handled when Firebase App Distribution is absent from release builds
        }
    }

    /**
     * Checks Firebase App Distribution for newer releases when bundled (debug builds).
     * If an update is available, displays the native Firebase update dialog.
     * If not signed in, standalone, or in release builds, redirects to the Firebase App Tester app or web portal.
     */
    fun triggerFirebaseAppDistributionUpdate(activity: Activity) {
        try {
            val task = requestFirebaseAppDistributionUpdateTask()
            if (task != null) {
                task.addOnFailureListener {
                    openFirebaseAppTesterOrDownloadPage(activity)
                }
            } else {
                openFirebaseAppTesterOrDownloadPage(activity)
            }
        } catch (_: Exception) {
            openFirebaseAppTesterOrDownloadPage(activity)
        } catch (_: LinkageError) {
            openFirebaseAppTesterOrDownloadPage(activity)
        }
    }

    /**
     * Launches the Firebase App Tester app if installed on the device,
     * or opens the Firebase App Distribution web portal for CORE testers.
     */
    fun openFirebaseAppTesterOrDownloadPage(context: Context) {
        val testerPackageName = "com.google.firebase.appdistribution.tester"
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(testerPackageName)
        if (launchIntent != null) {
            launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
        } else {
            val testerWebUri = android.net.Uri.parse(
                "https://appdistribution.firebase.google.com/testerapps/1:615472965967:android:09c7c5c0a804a04c423d3a"
            )
            val webIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, testerWebUri).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(webIntent)
            } catch (_: Exception) {}
        }
    }

    fun onResume(activity: Activity) {
        try {
            appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    _status.value = UpdateStatus.ReadyToInstall
                } else if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        activity,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
                        REQ_CODE_IN_APP_UPDATE
                    )
                }
            }
        } catch (_: Exception) {}
    }

    fun onDestroy() {
        try {
            appUpdateManager.unregisterListener(installStateListener)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val REQ_CODE_IN_APP_UPDATE = 8801
    }
}
