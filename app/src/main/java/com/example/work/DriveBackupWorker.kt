package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.utils.AppPreferencesManager
import com.example.utils.BackupManager
import com.example.utils.BackupState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DriveBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val WORK_NAME = "google_drive_auto_backup_work"
        private const val TAG = "DriveBackupWorker"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Log.d(TAG, "DriveBackupWorker triggered by WorkManager (attempt $runAttemptCount)...")

        val driveFolderUri = BackupManager.getDriveFolderUri(applicationContext)
        val driveEnabled = driveFolderUri != null &&
            AppPreferencesManager.isDriveAutoBackupEnabled(applicationContext)

        if (!driveEnabled) {
            Log.d(TAG, "Google Drive auto-backup is not active. Worker exiting.")
            if (driveFolderUri == null) {
                BackupManager.setPendingDriveBackup(applicationContext, false)
                BackupManager.updateBackupStatus(
                    applicationContext,
                    BackupState.NOT_CONFIGURED,
                    0L,
                    null
                )
            }
            return@withContext Result.success()
        }

        val isOnline = BackupManager.isNetworkAvailable(applicationContext)
        if (!isOnline) {
            Log.d(TAG, "Device is offline. Queuing Google Drive backup retry.")
            BackupManager.setPendingDriveBackup(applicationContext, true)
            BackupManager.updateBackupStatus(
                applicationContext,
                BackupState.PENDING_OFFLINE,
                BackupManager.getLastDriveBackupTime(applicationContext),
                "Offline: waiting for network connection"
            )
            return@withContext Result.retry()
        }

        val success = BackupManager.performPendingDriveBackup(applicationContext)
        if (success) Result.success() else Result.retry()
    }
}
