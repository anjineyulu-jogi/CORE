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
            _status.value = UpdateStatus.Error(e.message ?: "Failed to start in-app update")
        }
    }

    fun completeUpdate() {
        try {
            appUpdateManager.completeUpdate()
        } catch (e: Exception) {
            _status.value = UpdateStatus.Error(e.message ?: "Failed to install downloaded update")
        }
    }

    fun checkFirebaseAppDistributionUpdates() {
        try {
            val appDistribution = com.google.firebase.appdistribution.FirebaseAppDistribution.getInstance()
            appDistribution.updateIfNewReleaseAvailable()
        } catch (_: Exception) {
            // Gracefully handled if not run within App Distribution test environment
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

        checkFirebaseAppDistributionUpdates()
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
