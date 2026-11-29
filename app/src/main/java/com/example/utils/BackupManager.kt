// Do not change applicationId or signing.
package com.example.utils

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import androidx.work.*
import com.example.BuildConfig
import com.example.data.AppDatabase
import com.example.data.CategoryEntity
import com.example.data.CustomerEntity
import com.example.data.MonthlyExpenseEntity
import com.example.data.TransactionEntity
import com.example.security.DriveCloudError
import com.example.security.EncryptedBackupCodec
import com.example.security.GoogleDriveCloudClient
import com.example.security.Pbkdf2Sha256
import com.example.security.SecurityVault
import com.example.work.DriveBackupWorker
import com.example.work.LocalBackupWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class BackupState {
    SUCCESS,
    PENDING_OFFLINE,
    FAILED,
    IN_PROGRESS,
    NOT_CONFIGURED
}

data class DriveBackupStatus(
    val state: BackupState = BackupState.NOT_CONFIGURED,
    val lastBackupTimestamp: Long = 0L,
    val lastBackupFormatted: String? = null,
    val errorMessage: String? = null,
    val folderName: String? = null
)

data class DailyBackupInfo(
    val fileName: String,
    val dateDisplay: String,
    val dateIso: String,
    val timestamp: Long,
    val fileSizeStr: String,
    val file: File
)

data class DriveBackupInfo(
    val fileName: String,
    val dateDisplay: String,
    val dateIso: String,
    val timestamp: Long,
    val fileSizeStr: String,
    val uri: Uri
)

object BackupManager {
    private const val TAG = "BackupManager"
    private const val BACKUP_DIR_NAME = "daily_backups"
    private const val PREFS_NAME = "backup_prefs"
    private const val KEY_LAST_BACKUP_DATE = "last_daily_backup_date"
    private const val KEY_DRIVE_FOLDER_URI = "drive_backup_folder_uri"
    private const val KEY_DRIVE_ROOT_TREE_URI = "drive_backup_root_tree_uri"
    private const val KEY_DRIVE_FOLDER_NAME = "drive_backup_folder_name"
    private const val KEY_DATA_DIRTY = "backup_data_is_dirty"
    private const val KEY_LAST_CHANGE_TIME = "backup_last_change_time"
    private const val KEY_LAST_BACKUP_TIME = "backup_last_backup_time"
    private const val KEY_PENDING_DRIVE_BACKUP = "pending_drive_backup"
    private const val KEY_LAST_DRIVE_BACKUP_TIME = "last_drive_backup_time"
    private const val KEY_LAST_BACKUP_STATUS = "backup_last_status"
    private const val KEY_LAST_BACKUP_ERROR = "backup_last_error"
    private const val KEY_LAST_LOCAL_BACKUP_TIME = "last_local_backup_time"
    private const val KEY_PENDING_OFFLINE_MUTATIONS = "pending_offline_mutations_count"
    private const val KEY_RESTORE_CHECKPOINT_SOURCE = "restore_checkpoint_source"
    private const val KEY_RESTORE_CHECKPOINT_CUSTOMERS = "restore_checkpoint_customers"
    private const val KEY_RESTORE_CHECKPOINT_TXS = "restore_checkpoint_txs"
    private const val STREAM_CHUNK_SIZE = 1000
    private const val BULK_TX_CHUNK_SIZE = 10_000

    // Retention policies
    const val MAX_LOCAL_BACKUP_COPIES = 7
    const val MAX_DRIVE_BACKUP_DAYS = 7
    const val DEDICATED_FOLDER_NAME = "DailyExpenseBackups"

    data class BackupLedgerSummary(
        val customerCount: Int = 0,
        val transactionCount: Int = 0,
        val imageCount: Int = 0,
        val totalBalance: Double = 0.0,
        val expenseCount: Int = 0
    )

    data class BackupRestorePreview(
        val isEncrypted: Boolean,
        val header: EncryptedBackupCodec.BackupEnvelopeHeader? = null,
        val customerCount: Int = 0,
        val transactionCount: Int = 0,
        val expenseCount: Int = 0,
        val imageCount: Int = 0,
        val profileName: String = "",
        val businessName: String = "",
        val appLockEnabled: Boolean = false
    )

    sealed class AtomicRestoreOutcome {
        data class Success(
            val customerCount: Int,
            val transactionCount: Int,
            val expenseCount: Int,
            val imageCount: Int,
            val profilePayload: StreamingProfilePayload?,
            val appLockPromptNeeded: Boolean,
            val wasEncrypted: Boolean
        ) : AtomicRestoreOutcome()

        data class WrongCredentials(
            val message: String,
            val bruteForceStatus: SecurityVault.BruteForceStatus
        ) : AtomicRestoreOutcome()

        data class AccountMismatch(
            val expectedMaskedEmail: String
        ) : AtomicRestoreOutcome()

        data class Failure(val message: String) : AtomicRestoreOutcome()
    }

    data class BackupExportPackage(
        val jsonString: String,
        val customerCount: Int,
        val transactionCount: Int,
        val hasUserProfile: Boolean,
        val imageCount: Int = 0,
        val totalBalance: Double = 0.0
    )

    data class BackupTransferProgress(
        val isActive: Boolean = false,
        val isExport: Boolean = true,
        val phase: String = "",
        val processedRows: Int = 0,
        val totalRows: Int = 0,
        val canCancel: Boolean = true,
        val cancelled: Boolean = false,
        val errorMessage: String? = null,
        val canResume: Boolean = false
    ) {
        val fraction: Float
            get() = if (totalRows > 0) (processedRows.toFloat() / totalRows.toFloat()).coerceIn(0f, 1f) else 0f
        val percent: Int
            get() = (fraction * 100f).toInt().coerceIn(0, 100)
    }

    data class StreamingProfilePayload(
        val name: String,
        val businessName: String,
        val phone: String,
        val email: String,
        val profileImageBase64: String?
    )

    data class StreamingRestoreResult(
        val success: Boolean,
        val cancelled: Boolean = false,
        val customersAdded: Int = 0,
        val transactionsAdded: Int = 0,
        val expensesAdded: Int = 0,
        val profilePayload: StreamingProfilePayload? = null,
        val errorMessage: String? = null
    )

    private val backupScope = CoroutineScope(Dispatchers.IO + Job())
    private val backupMutex = Mutex()
    private var debounceJob: Job? = null
    private val isNetworkCallbackRegistered = AtomicBoolean(false)
    private val transferCancelled = AtomicBoolean(false)

    private val _transferProgressFlow = MutableStateFlow(BackupTransferProgress())
    val transferProgressFlow: StateFlow<BackupTransferProgress> = _transferProgressFlow.asStateFlow()

    private val _backupStatusFlow = MutableStateFlow(
        DriveBackupStatus(
            state = BackupState.NOT_CONFIGURED,
            lastBackupTimestamp = 0L,
            lastBackupFormatted = null,
            errorMessage = null,
            folderName = null
        )
    )
    val backupStatusFlow: StateFlow<DriveBackupStatus> = _backupStatusFlow.asStateFlow()

    private val _lastLocalBackupTimeFlow = MutableStateFlow(0L)
    val lastLocalBackupTimeFlow: StateFlow<Long> = _lastLocalBackupTimeFlow.asStateFlow()

    private val _isOnlineFlow = MutableStateFlow(true)
    val isOnlineFlow: StateFlow<Boolean> = _isOnlineFlow.asStateFlow()

    private val _pendingOfflineMutationsFlow = MutableStateFlow(0)
    val pendingOfflineMutationsFlow: StateFlow<Int> = _pendingOfflineMutationsFlow.asStateFlow()

    private val _pendingDriveBackupFlow = MutableStateFlow(false)
    val pendingDriveBackupFlow: StateFlow<Boolean> = _pendingDriveBackupFlow.asStateFlow()

    private val _driveFolderNameFlow = MutableStateFlow<String?>(null)
    val driveFolderNameFlow: StateFlow<String?> = _driveFolderNameFlow.asStateFlow()

    fun cancelActiveTransfer() {
        transferCancelled.set(true)
    }

    fun dismissTransferProgress() {
        _transferProgressFlow.value = BackupTransferProgress()
    }

    fun getRestoreCheckpointOffset(context: Context, sourceKey: String): Pair<Int, Int>? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedSource = prefs.getString(KEY_RESTORE_CHECKPOINT_SOURCE, null) ?: return null
        if (savedSource != sourceKey) return null
        val custOffset = prefs.getInt(KEY_RESTORE_CHECKPOINT_CUSTOMERS, 0)
        val txOffset = prefs.getInt(KEY_RESTORE_CHECKPOINT_TXS, 0)
        return if (custOffset > 0 || txOffset > 0) (custOffset to txOffset) else null
    }

    private fun saveRestoreCheckpoint(context: Context, sourceKey: String, custDone: Int, txDone: Int) {
        if (sourceKey.isBlank()) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RESTORE_CHECKPOINT_SOURCE, sourceKey)
            .putInt(KEY_RESTORE_CHECKPOINT_CUSTOMERS, custDone)
            .putInt(KEY_RESTORE_CHECKPOINT_TXS, txDone)
            .apply()
    }

    fun clearRestoreCheckpoint(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_RESTORE_CHECKPOINT_SOURCE)
            .remove(KEY_RESTORE_CHECKPOINT_CUSTOMERS)
            .remove(KEY_RESTORE_CHECKPOINT_TXS)
            .apply()
    }

    fun shouldShowBackupAlert(
        driveConnected: Boolean,
        pendingCount: Int,
        backupTaken: Boolean = true,
        backupState: BackupState = BackupState.SUCCESS
    ): Boolean =
        !driveConnected ||
            !backupTaken ||
            pendingCount > 0 ||
            backupState == BackupState.PENDING_OFFLINE ||
            backupState == BackupState.FAILED ||
            backupState == BackupState.IN_PROGRESS

    fun isCloudOAuthConnected(context: Context): Boolean {
        val acct = SecurityVault.getGoogleAccountState(context)
        return acct.signedIn && acct.driveAuthorized
    }

    fun isDriveConnected(context: Context): Boolean {
        return getDriveFolderUri(context) != null || isCloudOAuthConnected(context)
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        AppPreferencesManager.init(appContext)
        SecurityVault.init(appContext)
        _isOnlineFlow.value = isNetworkAvailable(appContext)
        _lastLocalBackupTimeFlow.value = getLastLocalBackupTime(appContext)
        _pendingOfflineMutationsFlow.value = getPendingOfflineMutationsCount(appContext)
        _pendingDriveBackupFlow.value = hasPendingDriveBackup(appContext)
        _driveFolderNameFlow.value = getDriveFolderName(appContext)
        refreshBackupStatus(appContext)
        registerNetworkMonitor(appContext)
        schedulePeriodicLocalBackup(appContext)

        backupScope.launch {
            val hasUnsyncedDb = hasUnsyncedDatabaseEntries(appContext) || getPendingOfflineMutationsCount(appContext) > 0
            val needsInitialOrQueuedBackup = hasPendingDriveBackup(appContext) ||
                hasUnsyncedDb ||
                getLastDriveBackupTime(appContext) == 0L
            val hasDrivePending = needsInitialOrQueuedBackup &&
                isDriveConnected(appContext) &&
                AppPreferencesManager.isDriveAutoBackupEnabled(appContext)

            if (hasDrivePending) {
                Log.d(TAG, "Init: Detected pending offline Drive backup/entries. Enqueueing WorkManager task...")
                enqueueDriveBackupWork(appContext)
                if (isNetworkAvailable(appContext)) {
                    val driveOk = performPendingDriveBackup(appContext)
                    markAllCloudSyncedIfReady(appContext, driveOk)
                }
            }
        }
    }

    fun schedulePeriodicLocalBackup(context: Context) {
        try {
            val request = PeriodicWorkRequestBuilder<LocalBackupWorker>(7, TimeUnit.DAYS)
                .addTag("periodic_local_backup")
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                LocalBackupWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            Log.d(TAG, "Scheduled 7-day periodic LocalBackupWorker (max $MAX_LOCAL_BACKUP_COPIES local copies).")
        } catch (e: Exception) {
            Log.w(TAG, "Could not schedule periodic LocalBackupWorker: ${e.message}")
        }
    }

    private fun registerNetworkMonitor(context: Context) {
        if (isNetworkCallbackRegistered.getAndSet(true)) return

        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val networkRequest = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()

                cm.registerNetworkCallback(networkRequest, object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        _isOnlineFlow.value = true
                        backupScope.launch {
                            delay(600)
                            syncPendingDriveBackupOnConnectivityRestored(context, network)
                        }
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        _isOnlineFlow.value = hasInternet || isNetworkAvailable(context)
                        if (hasInternet) {
                            backupScope.launch {
                                syncPendingDriveBackupOnConnectivityRestored(context, network)
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        _isOnlineFlow.value = isNetworkAvailable(context)
                        if (hasPendingDriveBackup(context)) {
                            updateBackupStatus(
                                context,
                                BackupState.PENDING_OFFLINE,
                                getLastDriveBackupTime(context),
                                "Offline: queued for automatic upload"
                            )
                        }
                    }
                })
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not register NetworkCallback: ${e.message}")
        }
    }

    private suspend fun syncPendingDriveBackupOnConnectivityRestored(
        context: Context,
        network: Network? = null
    ) {
        val driveConfigured = isDriveConnected(context) &&
            AppPreferencesManager.isDriveAutoBackupEnabled(context)
        if (!driveConfigured) return

        val hasUnsyncedDb = hasUnsyncedDatabaseEntries(context) || getPendingOfflineMutationsCount(context) > 0
        val currentState = _backupStatusFlow.value.state
        val needsBackup = hasPendingDriveBackup(context) ||
            hasUnsyncedDb ||
            getLastDriveBackupTime(context) == 0L ||
            currentState == BackupState.PENDING_OFFLINE ||
            currentState == BackupState.FAILED

        if (needsBackup) {
            enqueueDriveBackupWork(context)
            val driveOk = performPendingDriveBackup(context, networkOverride = network)
            markAllCloudSyncedIfReady(context, driveOk)
        }
    }

    fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (e: Exception) {
            false
        }
    }

    private fun isNetworkReadyForUpload(context: Context, networkOverride: Network?): Boolean {
        if (isNetworkAvailable(context)) return true
        if (networkOverride == null) return false
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val caps = cm.getNetworkCapabilities(networkOverride) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    private fun getBackupDir(context: Context): File {
        val dir = File(context.filesDir, BACKUP_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getLastLocalBackupTime(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getLong(KEY_LAST_LOCAL_BACKUP_TIME, 0L)
        if (stored > 0L) return stored
        val newestFile = getDailyBackups(context).firstOrNull()?.timestamp ?: 0L
        if (newestFile > 0L) {
            prefs.edit().putLong(KEY_LAST_LOCAL_BACKUP_TIME, newestFile).apply()
        }
        return newestFile
    }

    fun getPendingOfflineMutationsCount(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_PENDING_OFFLINE_MUTATIONS, 0)
    }

    fun incrementPendingOfflineMutations(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = prefs.getInt(KEY_PENDING_OFFLINE_MUTATIONS, 0) + 1
        prefs.edit().putInt(KEY_PENDING_OFFLINE_MUTATIONS, next).apply()
        _pendingOfflineMutationsFlow.value = next
    }

    fun clearPendingOfflineMutations(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_PENDING_OFFLINE_MUTATIONS, 0).apply()
        _pendingOfflineMutationsFlow.value = 0
    }

    suspend fun hasUnsyncedDatabaseEntries(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(context)
            db.transactionDao().getUnsyncedCountDirect() > 0 ||
                db.monthlyExpenseDao().getUnsyncedCountDirect() > 0
        } catch (_: Exception) {
            false
        }
    }

    suspend fun markAllCloudSyncedIfReady(
        context: Context,
        driveSucceeded: Boolean
    ) = withContext(Dispatchers.IO) {
        val driveConfigured = isDriveConnected(context) &&
            AppPreferencesManager.isDriveAutoBackupEnabled(context)
        if (!driveConfigured) return@withContext

        if (driveSucceeded) {
            try {
                val db = AppDatabase.getDatabase(context)
                db.withTransaction {
                    db.transactionDao().markAllSynced()
                    db.monthlyExpenseDao().markAllSynced()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not mark DB entries synced: ${e.message}")
            }
            clearPendingOfflineMutations(context)
            markBackupCompleted(context)
        }
    }

    fun markDataChanged(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_DATA_DIRTY, true)
            .putLong(KEY_LAST_CHANGE_TIME, System.currentTimeMillis())
            .apply()
    }

    fun notifyDataChanged(context: Context) {
        val appContext = context.applicationContext
        markDataChanged(appContext)

        val online = isNetworkAvailable(appContext)
        _isOnlineFlow.value = online
        val driveConfigured = isDriveConnected(appContext) &&
            AppPreferencesManager.isDriveAutoBackupEnabled(appContext)

        if (driveConfigured && !online) {
            setPendingDriveBackup(appContext, true)
            updateBackupStatus(
                appContext,
                BackupState.PENDING_OFFLINE,
                getLastDriveBackupTime(appContext),
                "Offline: queued for automatic upload"
            )
        }
        if (driveConfigured) {
            enqueueDriveBackupWork(appContext)
        }

        debounceJob?.cancel()
        debounceJob = backupScope.launch {
            delay(350)
            executeAutoBackupPipeline(appContext)
        }
    }

    fun enqueueDriveBackupWork(context: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<DriveBackupWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    15,
                    TimeUnit.SECONDS
                )
                .addTag("google_drive_auto_backup")
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                DriveBackupWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue WorkManager task: ${e.message}", e)
        }
    }

    private suspend fun executeAutoBackupPipeline(context: Context) = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            try {
                // 1. Streaming Local Backup directly to disk (encrypted when protection is ON, O(1) RAM)
                val localInfo = performDailyBackup(context)
                val backupFile = localInfo?.file
                if (backupFile == null || !backupFile.exists() || backupFile.length() == 0L) {
                    return@withLock
                }

                // 2. Cloud / Google Drive Auto-Backup via OAuth API and/or SAF folder
                val driveConnected = isDriveConnected(context)
                var driveOk = false
                if (driveConnected && AppPreferencesManager.isDriveAutoBackupEnabled(context)) {
                    val online = isNetworkAvailable(context)
                    if (online) {
                        updateBackupStatus(context, BackupState.IN_PROGRESS, getLastDriveBackupTime(context), null)
                        val (success, errState, errMsg) = uploadBackupFileToConfiguredClouds(context, backupFile)
                        if (success) {
                            driveOk = true
                            val now = System.currentTimeMillis()
                            setPendingDriveBackup(context, false)
                            updateBackupStatus(context, BackupState.SUCCESS, now, null)
                        } else {
                            setPendingDriveBackup(context, true)
                            updateBackupStatus(
                                context,
                                errState,
                                getLastDriveBackupTime(context),
                                errMsg ?: "Upload failed. Will retry automatically."
                            )
                            enqueueDriveBackupWork(context)
                        }
                    } else {
                        setPendingDriveBackup(context, true)
                        updateBackupStatus(
                            context,
                            BackupState.PENDING_OFFLINE,
                            getLastDriveBackupTime(context),
                            "Offline: queued for automatic upload"
                        )
                        enqueueDriveBackupWork(context)
                    }
                } else if (!driveConnected) {
                    updateBackupStatus(context, BackupState.NOT_CONFIGURED, 0L, null)
                }

                if (driveOk) {
                    markAllCloudSyncedIfReady(context, driveOk)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in auto-backup pipeline: ${e.message}", e)
                updateBackupStatus(context, BackupState.FAILED, getLastDriveBackupTime(context), e.message)
            }
        }
    }

    private suspend fun uploadBackupFileToConfiguredClouds(
        context: Context,
        backupFile: File
    ): Triple<Boolean, BackupState, String?> {
        var anyAttempted = false
        var allOk = true
        var lastState = BackupState.FAILED
        var lastError: String? = null

        if (isCloudOAuthConnected(context)) {
            anyAttempted = true
            val preview = inspectBackupFile(backupFile)
            val summary = computeCurrentLedgerSummary(context)
            val acct = SecurityVault.getGoogleAccountState(context)
            val props = mapOf(
                "encrypted" to preview.isEncrypted.toString(),
                "customers" to (preview.header?.customerCount ?: summary.customerCount).toString(),
                "transactions" to (preview.header?.transactionCount ?: summary.transactionCount).toString(),
                "expenses" to (preview.header?.expenseCount ?: summary.expenseCount).toString(),
                "images" to (preview.header?.imageCount ?: summary.imageCount).toString(),
                "app_version" to BuildConfig.VERSION_NAME,
                "masked_email" to acct.maskedEmail,
                "email_hash" to acct.emailHash,
                "created_at" to System.currentTimeMillis().toString()
            )
            val uploadRes = GoogleDriveCloudClient.uploadVerifiedBackupAndPrune(
                context = context,
                fileName = backupFile.name,
                sourceFile = backupFile,
                metadataProps = props
            )
            if (uploadRes.isFailure) {
                allOk = false
                val err = uploadRes.exceptionOrNull()
                lastState = if (err is DriveCloudError.Offline) BackupState.PENDING_OFFLINE else BackupState.FAILED
                lastError = err?.message ?: "Cloud upload failed"
            }
        }

        if (getDriveFolderUri(context) != null) {
            anyAttempted = true
            val safOk = performDriveAutoBackupFromFile(context, backupFile)
            if (!safOk) {
                allOk = false
                lastState = BackupState.FAILED
                if (lastError == null) lastError = "Drive folder upload failed. Will retry."
            }
        }

        return Triple(anyAttempted && allOk, lastState, lastError)
    }

    fun hasUnbackedChanges(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DATA_DIRTY, false)
    }

    fun hasPendingDriveBackup(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PENDING_DRIVE_BACKUP, false)
    }

    fun setPendingDriveBackup(context: Context, pending: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_PENDING_DRIVE_BACKUP, pending)
            .apply()
        _pendingDriveBackupFlow.value = pending
    }

    fun getLastDriveBackupTime(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_DRIVE_BACKUP_TIME, 0L)
    }

    fun updateBackupStatus(
        context: Context,
        state: BackupState,
        timestamp: Long,
        errorMessage: String? = null
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putString(KEY_LAST_BACKUP_STATUS, state.name)
            .putLong(KEY_LAST_DRIVE_BACKUP_TIME, timestamp)
        if (errorMessage != null) {
            editor.putString(KEY_LAST_BACKUP_ERROR, errorMessage)
        } else {
            editor.remove(KEY_LAST_BACKUP_ERROR)
        }
        editor.apply()

        val folderName = getDriveFolderName(context)
        _driveFolderNameFlow.value = folderName
        val formatted = if (timestamp > 0) formatTimestamp(timestamp) else null
        _backupStatusFlow.value = DriveBackupStatus(
            state = state,
            lastBackupTimestamp = timestamp,
            lastBackupFormatted = formatted,
            errorMessage = errorMessage,
            folderName = folderName
        )
    }

    fun refreshBackupStatus(context: Context): DriveBackupStatus {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val driveConnected = isDriveConnected(context)
        val acct = SecurityVault.getGoogleAccountState(context)
        val folderName = getDriveFolderName(context) ?: acct.maskedEmail.takeIf { it.isNotBlank() }
        val lastTime = prefs.getLong(KEY_LAST_DRIVE_BACKUP_TIME, 0L)
        val error = prefs.getString(KEY_LAST_BACKUP_ERROR, null)
        val isPending = prefs.getBoolean(KEY_PENDING_DRIVE_BACKUP, false)
        val storedStatus = prefs.getString(KEY_LAST_BACKUP_STATUS, null)

        _driveFolderNameFlow.value = folderName
        _pendingDriveBackupFlow.value = isPending
        _pendingOfflineMutationsFlow.value = getPendingOfflineMutationsCount(context)

        val state = when {
            !driveConnected -> BackupState.NOT_CONFIGURED
            isPending && !isNetworkAvailable(context) -> BackupState.PENDING_OFFLINE
            storedStatus == BackupState.FAILED.name -> BackupState.FAILED
            storedStatus == BackupState.IN_PROGRESS.name -> BackupState.IN_PROGRESS
            isPending -> BackupState.PENDING_OFFLINE
            lastTime > 0 -> BackupState.SUCCESS
            else -> BackupState.PENDING_OFFLINE
        }

        val formatted = if (lastTime > 0) formatTimestamp(lastTime) else null
        val status = DriveBackupStatus(
            state = state,
            lastBackupTimestamp = lastTime,
            lastBackupFormatted = formatted,
            errorMessage = error,
            folderName = folderName
        )
        _backupStatusFlow.value = status
        return status
    }

    private fun formatTimestamp(timestamp: Long): String {
        return LedgerDateFormatter.formatRelativeTimestamp(timestamp)
    }

    suspend fun performPendingDriveBackup(
        context: Context,
        networkOverride: Network? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isDriveConnected(context)) {
            setPendingDriveBackup(context, false)
            updateBackupStatus(context, BackupState.NOT_CONFIGURED, 0L, null)
            return@withContext false
        }

        if (!isNetworkReadyForUpload(context, networkOverride)) {
            updateBackupStatus(
                context,
                BackupState.PENDING_OFFLINE,
                getLastDriveBackupTime(context),
                "Offline: waiting for network connection"
            )
            return@withContext false
        }

        backupMutex.withLock {
            try {
                val hasUnsyncedDb = hasUnsyncedDatabaseEntries(context) || getPendingOfflineMutationsCount(context) > 0
                if (!hasPendingDriveBackup(context) &&
                    !hasUnsyncedDb &&
                    getLastDriveBackupTime(context) > 0L &&
                    _backupStatusFlow.value.state == BackupState.SUCCESS
                ) {
                    return@withLock true
                }

                updateBackupStatus(context, BackupState.IN_PROGRESS, getLastDriveBackupTime(context), null)
                val localInfo = performDailyBackup(context)
                val backupFile = localInfo?.file
                if (backupFile != null && backupFile.exists() && backupFile.length() > 0L) {
                    val (success, errState, errMsg) = uploadBackupFileToConfiguredClouds(context, backupFile)
                    if (success) {
                        val now = System.currentTimeMillis()
                        setPendingDriveBackup(context, false)
                        markAllCloudSyncedIfReady(context, driveSucceeded = true)
                        updateBackupStatus(context, BackupState.SUCCESS, now, null)
                        runCatching {
                            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(DriveBackupWorker.WORK_NAME)
                        }
                        return@withLock true
                    } else {
                        setPendingDriveBackup(context, true)
                        updateBackupStatus(
                            context,
                            errState,
                            getLastDriveBackupTime(context),
                            errMsg ?: "Upload failed. Will retry automatically."
                        )
                        enqueueDriveBackupWork(context)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed executing pending Drive backup: ${e.message}", e)
                setPendingDriveBackup(context, true)
                updateBackupStatus(context, BackupState.FAILED, getLastDriveBackupTime(context), e.message)
                enqueueDriveBackupWork(context)
            }
            return@withLock false
        }
    }

    fun markBackupCompleted(context: Context) {
        val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_DATA_DIRTY, false)
            .putString(KEY_LAST_BACKUP_DATE, todayIso)
            .putLong(KEY_LAST_BACKUP_TIME, System.currentTimeMillis())
            .apply()
    }

    fun saveDriveFolderUri(context: Context, pickedUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(pickedUri, flags)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to take persistable URI permission: ${e.message}")
        }

        val pickedDoc = DocumentFile.fromTreeUri(context, pickedUri)
        var targetFolderDoc: DocumentFile? = null

        if (pickedDoc != null) {
            targetFolderDoc = if (pickedDoc.name == DEDICATED_FOLDER_NAME) {
                pickedDoc
            } else {
                val existingSub = pickedDoc.findFile(DEDICATED_FOLDER_NAME)
                if (existingSub != null && existingSub.isDirectory) {
                    existingSub
                } else {
                    pickedDoc.createDirectory(DEDICATED_FOLDER_NAME) ?: pickedDoc
                }
            }
        }

        val finalFolderUri = targetFolderDoc?.uri ?: pickedUri
        val folderName = DEDICATED_FOLDER_NAME

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_DRIVE_FOLDER_URI, finalFolderUri.toString())
            .putString(KEY_DRIVE_ROOT_TREE_URI, pickedUri.toString())
            .putString(KEY_DRIVE_FOLDER_NAME, folderName)
            .apply()
        _driveFolderNameFlow.value = folderName

        if (!isNetworkAvailable(context)) {
            setPendingDriveBackup(context, true)
            updateBackupStatus(context, BackupState.PENDING_OFFLINE, 0L, "Offline: queued for automatic upload")
            enqueueDriveBackupWork(context)
            return
        }

        updateBackupStatus(context, BackupState.IN_PROGRESS, 0L, null)

        backupScope.launch {
            try {
                val localInfo = performDailyBackup(context)
                val backupFile = localInfo?.file
                if (backupFile != null && backupFile.exists() && backupFile.length() > 0L) {
                    val success = performDriveAutoBackupFromFile(context, backupFile)
                    if (success) {
                        val now = System.currentTimeMillis()
                        setPendingDriveBackup(context, false)
                        markAllCloudSyncedIfReady(context, driveSucceeded = true)
                        updateBackupStatus(context, BackupState.SUCCESS, now, null)
                    } else {
                        setPendingDriveBackup(context, true)
                        updateBackupStatus(context, BackupState.FAILED, 0L, "Initial backup failed")
                        enqueueDriveBackupWork(context)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Initial backup to new Drive folder failed: ${e.message}")
                setPendingDriveBackup(context, true)
                updateBackupStatus(context, BackupState.FAILED, 0L, e.message)
                enqueueDriveBackupWork(context)
            }
        }
    }

    fun getDriveFolderUri(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DRIVE_FOLDER_URI, null)
    }

    fun getDriveFolderName(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DRIVE_FOLDER_NAME, null)
    }

    fun clearDriveFolderUri(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_DRIVE_FOLDER_URI)
            .remove(KEY_DRIVE_ROOT_TREE_URI)
            .remove(KEY_DRIVE_FOLDER_NAME)
            .remove(KEY_PENDING_DRIVE_BACKUP)
            .remove(KEY_LAST_BACKUP_STATUS)
            .remove(KEY_LAST_BACKUP_ERROR)
            .apply()
        _driveFolderNameFlow.value = null
        _pendingDriveBackupFlow.value = false
        updateBackupStatus(context, BackupState.NOT_CONFIGURED, 0L, null)
    }

    fun getDailyBackups(context: Context): List<DailyBackupInfo> {
        val dir = getBackupDir(context)
        val files = dir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") } ?: emptyArray()

        return files.map { file ->
            val len = file.length()
            val sizeStr = when {
                len < 1024L -> "$len B"
                len < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", len / 1024.0)
                else -> String.format(Locale.US, "%.1f MB", len / (1024.0 * 1024.0))
            }
            val lastMod = file.lastModified()
            val dateIso = try {
                file.name.removePrefix("backup_").removeSuffix(".json")
            } catch (_: Exception) {
                LedgerDateFormatter.formatIsoDate(lastMod)
            }

            DailyBackupInfo(
                fileName = file.name,
                dateDisplay = LedgerDateFormatter.formatDateTimeWithYear(lastMod),
                dateIso = dateIso,
                timestamp = lastMod,
                fileSizeStr = sizeStr,
                file = file
            )
        }.sortedByDescending { it.timestamp }
    }

    fun getDriveBackups(context: Context): List<DriveBackupInfo> {
        val uriStr = getDriveFolderUri(context) ?: return emptyList()
        return try {
            val folderUri = Uri.parse(uriStr)
            var folder = DocumentFile.fromTreeUri(context, folderUri) ?: DocumentFile.fromSingleUri(context, folderUri)
            if (folder == null || !folder.exists()) return emptyList()

            if (folder.name != DEDICATED_FOLDER_NAME && folder.isDirectory) {
                val sub = folder.findFile(DEDICATED_FOLDER_NAME)
                if (sub != null && sub.isDirectory) {
                    folder = sub
                }
            }

            val backupFiles = folder.listFiles().filter {
                it.isFile && (it.name?.startsWith("backup_") == true || it.name?.endsWith(".json") == true)
            }

            backupFiles.map { doc ->
                val len = doc.length()
                val sizeStr = when {
                    len < 1024L -> "$len B"
                    len < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", len / 1024.0)
                    else -> String.format(Locale.US, "%.1f MB", len / (1024.0 * 1024.0))
                }
                val lastMod = doc.lastModified()
                val fileName = doc.name ?: "backup.json"
                val dateIso = try {
                    fileName.removePrefix("backup_").removeSuffix(".json")
                } catch (_: Exception) {
                    LedgerDateFormatter.formatIsoDate(lastMod)
                }

                DriveBackupInfo(
                    fileName = fileName,
                    dateDisplay = LedgerDateFormatter.formatDateTimeWithYear(lastMod),
                    dateIso = dateIso,
                    timestamp = lastMod,
                    fileSizeStr = sizeStr,
                    uri = doc.uri
                )
            }.sortedByDescending { it.timestamp }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to list Drive backups: ${e.message}")
            emptyList()
        }
    }

    private fun extractImagePathsList(multiPathString: String?): List<String> {
        if (multiPathString.isNullOrBlank()) return emptyList()
        return multiPathString.split('|', ',').map { it.trim() }.filter { it.isNotBlank() }
    }

    /**
     * Streaming JSON backup writer using android.util.JsonWriter over a BufferedWriter,
     * reading Room tables in 1,000-row keyset chunks so memory stays O(1) even for 900,000+ rows.
     */
    suspend fun exportBackupToStream(
        context: Context,
        outputStream: OutputStream,
        trackProgress: Boolean = false
    ): BackupLedgerSummary = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val custDao = db.customerDao()
        val txDao = db.transactionDao()
        val expDao = db.monthlyExpenseDao()
        val catDao = db.categoryDao()

        val custCount = custDao.getCustomerCountDirect()
        val txCount = txDao.getTransactionCountDirect()
        val expCount = expDao.getExpenseCountDirect()
        val totalRows = (custCount + txCount + expCount).coerceAtLeast(1)

        if (trackProgress) {
            transferCancelled.set(false)
            _transferProgressFlow.value = BackupTransferProgress(
                isActive = true,
                isExport = true,
                phase = "Preparing backup stream...",
                processedRows = 0,
                totalRows = totalRows,
                canCancel = true
            )
        }

        val summaryTuple = custDao.getDashboardSummaryTupleDirect()
        val categories = catDao.getAllCategoriesDirect()

        val userPrefs = context.getSharedPreferences("user_prefs", Context.MODE_PRIVATE)
        val profileName = userPrefs.getString("user_name", "Kundan Sinh") ?: "Kundan Sinh"
        val profilePhone = userPrefs.getString("user_phone", "1234567890") ?: "1234567890"
        val profileEmail = userPrefs.getString("user_email", "Store@gmail.com") ?: "Store@gmail.com"
        val profileBusiness = userPrefs.getString("business_name", "General Store").let {
            if (it == "Only General store" || it == "Rajesh General Store") "General Store" else (it ?: "General Store")
        }
        val savedProfileUri = userPrefs.getString("profile_image_uri", null)
        val fallbackAvatarFile = File(context.filesDir, "user_profile_avatar.jpg")
        val avatarSource = when {
            !savedProfileUri.isNullOrBlank() -> savedProfileUri
            fallbackAvatarFile.exists() && fallbackAvatarFile.length() > 0L -> fallbackAvatarFile.absolutePath
            else -> null
        }
        val profileImageBase64 = ImageUtils.encodeImageToBase64(context, avatarSource, maxDimension = 1024, quality = 85)
        var totalExportedImages = if (!profileImageBase64.isNullOrBlank()) 1 else 0
        var processedRows = 0

        val writer = JsonWriter(BufferedWriter(OutputStreamWriter(outputStream, Charsets.UTF_8), 65536))
        writer.setIndent("")
        try {
            writer.beginObject()
            writer.name("version").value(2)
            writer.name("exportedAt").value(System.currentTimeMillis())

            writer.name("userProfile").beginObject()
            writer.name("name").value(profileName)
            writer.name("businessName").value(profileBusiness)
            writer.name("phone").value(profilePhone)
            writer.name("email").value(profileEmail)
            if (!profileImageBase64.isNullOrBlank()) {
                writer.name("profileImageBase64").value(profileImageBase64)
            }
            writer.endObject()

            writer.name("appSettings").beginObject()
            writer.name("themeMode").value(AppPreferencesManager.themeModeFlow.value.name)
            writer.name("language").value(AppPreferencesManager.languageFlow.value)
            writer.name("notificationsEnabled").value(AppPreferencesManager.isDueReminderEnabled(context))
            writer.name("dueReminderHour").value(AppPreferencesManager.getDueReminderHour(context))
            writer.name("dueReminderMinute").value(AppPreferencesManager.getDueReminderMinute(context))
            writer.name("autoDueSmsEnabled").value(AppPreferencesManager.isAutoDueSmsEnabled(context))
            writer.name("driveAutoBackupEnabled").value(AppPreferencesManager.isDriveAutoBackupEnabled(context))
            val appLockOn = userPrefs.getBoolean("is_pin_enabled", false) ||
                userPrefs.getBoolean("is_biometric_enabled", false)
            writer.name("appLockEnabled").value(appLockOn)
            writer.name("autoLockTimeoutSeconds").value(SecurityVault.autoLockTimeoutSecondsFlow.value)
            writer.name("hideRecentsPreview").value(SecurityVault.hideRecentsPreviewFlow.value)
            writer.name("blockScreenshots").value(SecurityVault.blockScreenshotsFlow.value)
            writer.endObject()

            // Stream customers in 1,000-row keyset chunks
            writer.name("customers").beginArray()
            var lastCustId = 0L
            while (true) {
                if (trackProgress && transferCancelled.get()) throw CancellationException("Backup cancelled")
                val chunk = custDao.getCustomersChunk(lastCustId, STREAM_CHUNK_SIZE)
                if (chunk.isEmpty()) break
                for (c in chunk) {
                    writer.beginObject()
                    writer.name("id").value(c.id)
                    writer.name("name").value(c.name)
                    writer.name("mobileNumber").value(c.mobileNumber)
                    writer.name("address").value(c.address)
                    writer.name("email").value(c.email)
                    writer.name("notes").value(c.notes)
                    writer.name("profilePhotoUri").value(c.profilePhotoUri ?: "")
                    writer.name("collectToday").value(c.collectToday)
                    writer.name("collectDueDate").value(c.collectDueDate ?: 0L)
                    writer.name("createdTimestamp").value(c.createdTimestamp)
                    writer.name("lastUpdatedTimestamp").value(c.lastUpdatedTimestamp)
                    writer.name("reminderEnabled").value(c.reminderEnabled)
                    val photoPaths = extractImagePathsList(c.profilePhotoUri)
                    if (photoPaths.isNotEmpty()) {
                        val encoded = photoPaths.mapNotNull { path ->
                            ImageUtils.encodeImageToBase64(context, path, maxDimension = 1600, quality = 88)
                        }
                        if (encoded.isNotEmpty()) {
                            totalExportedImages += encoded.size
                            writer.name("profilePhotoBase64List").beginArray()
                            encoded.forEach { writer.value(it) }
                            writer.endArray()
                            writer.name("profilePhotoBase64").value(encoded.first())
                        }
                    }
                    writer.endObject()
                }
                lastCustId = chunk.last().id
                processedRows += chunk.size
                if (trackProgress) {
                    _transferProgressFlow.value = _transferProgressFlow.value.copy(
                        phase = "Exporting customers ($processedRows/$totalRows)...",
                        processedRows = processedRows
                    )
                }
            }
            writer.endArray()

            // Stream transactions in 5,000-row keyset chunks
            writer.name("transactions").beginArray()
            var lastTxId = 0L
            while (true) {
                if (trackProgress && transferCancelled.get()) throw CancellationException("Backup cancelled")
                val chunk = txDao.getTransactionsChunk(lastTxId, BULK_TX_CHUNK_SIZE)
                if (chunk.isEmpty()) break
                for (t in chunk) {
                    writer.beginObject()
                    writer.name("id").value(t.id)
                    writer.name("customerId").value(t.customerId)
                    writer.name("transactionType").value(t.transactionType)
                    writer.name("amount").value(t.amount)
                    writer.name("dateTimestamp").value(t.dateTimestamp)
                    writer.name("comment").value(t.comment)
                    writer.name("category").value(t.category)
                    writer.name("paymentMode").value(t.paymentMode)
                    writer.name("status").value(t.status)
                    writer.name("attachmentPath").value(t.attachmentPath ?: "")
                    val attachPaths = extractImagePathsList(t.attachmentPath)
                    if (attachPaths.isNotEmpty()) {
                        val encoded = attachPaths.mapNotNull { path ->
                            ImageUtils.encodeImageToBase64(context, path, maxDimension = 1600, quality = 88)
                        }
                        if (encoded.isNotEmpty()) {
                            totalExportedImages += encoded.size
                            writer.name("attachmentBase64List").beginArray()
                            encoded.forEach { writer.value(it) }
                            writer.endArray()
                            writer.name("attachmentBase64").value(encoded.first())
                        }
                    }
                    writer.endObject()
                }
                lastTxId = chunk.last().id
                processedRows += chunk.size
                if (trackProgress) {
                    _transferProgressFlow.value = _transferProgressFlow.value.copy(
                        phase = "Exporting transactions ($processedRows/$totalRows)...",
                        processedRows = processedRows
                    )
                }
            }
            writer.endArray()

            // Stream monthly expenses in 1,000-row keyset chunks
            writer.name("monthlyExpenses").beginArray()
            var lastExpId = 0L
            while (true) {
                if (trackProgress && transferCancelled.get()) throw CancellationException("Backup cancelled")
                val chunk = expDao.getExpensesChunk(lastExpId, STREAM_CHUNK_SIZE)
                if (chunk.isEmpty()) break
                for (exp in chunk) {
                    writer.beginObject()
                    writer.name("id").value(exp.id)
                    writer.name("monthYear").value(exp.monthYear)
                    writer.name("title").value(exp.title)
                    writer.name("category").value(exp.category)
                    writer.name("amount").value(exp.amount)
                    writer.name("dateTimestamp").value(exp.dateTimestamp)
                    writer.name("notes").value(exp.notes)
                    writer.name("attachmentPath").value(exp.attachmentPath ?: "")
                    val attachPaths = extractImagePathsList(exp.attachmentPath)
                    if (attachPaths.isNotEmpty()) {
                        val encoded = attachPaths.mapNotNull { path ->
                            ImageUtils.encodeImageToBase64(context, path, maxDimension = 1600, quality = 88)
                        }
                        if (encoded.isNotEmpty()) {
                            totalExportedImages += encoded.size
                            writer.name("attachmentBase64List").beginArray()
                            encoded.forEach { writer.value(it) }
                            writer.endArray()
                            writer.name("attachmentBase64").value(encoded.first())
                        }
                    }
                    writer.endObject()
                }
                lastExpId = chunk.last().id
                processedRows += chunk.size
                if (trackProgress) {
                    _transferProgressFlow.value = _transferProgressFlow.value.copy(
                        phase = "Exporting expenses ($processedRows/$totalRows)...",
                        processedRows = processedRows
                    )
                }
            }
            writer.endArray()

            writer.name("categories").beginArray()
            for (cat in categories) {
                writer.beginObject()
                writer.name("name").value(cat.name)
                writer.name("isCustom").value(cat.isCustom)
                writer.name("iconName").value(cat.iconName)
                writer.name("colorHex").value(cat.colorHex)
                writer.endObject()
            }
            writer.endArray()

            writer.endObject()
            writer.flush()

            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress()
            }

            BackupLedgerSummary(
                customerCount = custCount,
                transactionCount = txCount,
                imageCount = totalExportedImages,
                totalBalance = summaryTuple.totalYouWillReceive - summaryTuple.totalYouNeedToPay,
                expenseCount = expCount
            )
        } catch (ce: CancellationException) {
            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress(
                    isActive = false,
                    isExport = true,
                    cancelled = true,
                    errorMessage = "Export cancelled"
                )
            }
            throw ce
        } catch (e: Exception) {
            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress(
                    isActive = false,
                    isExport = true,
                    errorMessage = e.localizedMessage ?: "Export failed"
                )
            }
            throw e
        }
    }

    suspend fun exportBackupToFileSmart(
        context: Context,
        targetFile: File,
        encryptIfConfigured: Boolean = true,
        trackProgress: Boolean = false
    ): BackupLedgerSummary? = withContext(Dispatchers.IO) {
        val plainTmp = File(context.cacheDir, "export_plain_${System.nanoTime()}.tmp")
        val encTmp = File(context.cacheDir, "export_enc_${System.nanoTime()}.tmp")
        try {
            val summary = BufferedOutputStream(FileOutputStream(plainTmp), 65536).use { bos ->
                val s = exportBackupToStream(context, bos, trackProgress = trackProgress)
                bos.flush()
                s
            }
            if (!plainTmp.exists() || plainTmp.length() == 0L) {
                return@withContext null
            }

            val encMaterial = if (encryptIfConfigured && SecurityVault.isProtectionConfigured(context)) {
                SecurityVault.getEnvelopeMaterialForExport(context)
            } else null

            targetFile.parentFile?.mkdirs()
            if (encMaterial != null) {
                try {
                    val header = EncryptedBackupCodec.BackupEnvelopeHeader(
                        iterations = encMaterial.kdfIterations,
                        saltPassphraseB64 = encMaterial.passphraseSaltB64,
                        wrappedDekByPassphraseB64 = encMaterial.wrappedDekByPassphraseB64,
                        saltRecoveryB64 = encMaterial.recoverySaltB64,
                        wrappedDekByRecoveryB64 = encMaterial.wrappedDekByRecoveryB64,
                        accountEmailHash = encMaterial.accountEmailHash,
                        maskedEmail = encMaterial.maskedEmail,
                        appVersionName = BuildConfig.VERSION_NAME,
                        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
                        createdAt = System.currentTimeMillis(),
                        customerCount = summary.customerCount,
                        transactionCount = summary.transactionCount,
                        expenseCount = summary.expenseCount,
                        imageCount = summary.imageCount,
                        totalBalance = summary.totalBalance
                    )
                    BufferedInputStream(FileInputStream(plainTmp), 65536).use { input ->
                        BufferedOutputStream(FileOutputStream(encTmp), 65536).use { out ->
                            EncryptedBackupCodec.encryptStream(input, out, header, encMaterial.dekBytes)
                            out.flush()
                        }
                    }
                } finally {
                    Pbkdf2Sha256.zeroize(encMaterial.dekBytes)
                }
                if (targetFile.exists()) targetFile.delete()
                if (!encTmp.renameTo(targetFile)) {
                    encTmp.copyTo(targetFile, overwrite = true)
                    encTmp.delete()
                }
            } else {
                if (targetFile.exists()) targetFile.delete()
                if (!plainTmp.renameTo(targetFile)) {
                    plainTmp.copyTo(targetFile, overwrite = true)
                    plainTmp.delete()
                }
            }
            summary
        } catch (ce: CancellationException) {
            null
        } catch (e: Exception) {
            Log.e(TAG, "exportBackupToFileSmart failed: ${e.message}", e)
            null
        } finally {
            plainTmp.delete()
            encTmp.delete()
        }
    }

    suspend fun exportBackupToUri(
        context: Context,
        targetUri: Uri,
        trackProgress: Boolean = true,
        encrypt: Boolean = SecurityVault.isProtectionConfigured(context)
    ): BackupLedgerSummary? = withContext(Dispatchers.IO) {
        val tempFile = File(context.cacheDir, "export_uri_${System.nanoTime()}.tmp")
        try {
            val summary = exportBackupToFileSmart(
                context = context,
                targetFile = tempFile,
                encryptIfConfigured = encrypt,
                trackProgress = trackProgress
            ) ?: return@withContext null

            val os = context.contentResolver.openOutputStream(targetUri) ?: return@withContext null
            os.use { stream ->
                BufferedInputStream(FileInputStream(tempFile), 65536).use { bis ->
                    bis.copyTo(stream, 65536)
                }
                stream.flush()
            }
            summary
        } catch (ce: CancellationException) {
            null
        } catch (e: Exception) {
            Log.e(TAG, "exportBackupToUri failed: ${e.message}", e)
            null
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Unified JSON export used for unit tests & small legacy callers; uses streaming JsonWriter
     * into a temporary file or buffer cleanly.
     */
    suspend fun exportFullBackupPackage(context: Context): BackupExportPackage = withContext(Dispatchers.IO) {
        try {
            val out = java.io.ByteArrayOutputStream(65536)
            val summary = exportBackupToStream(context, out, trackProgress = false)
            BackupExportPackage(
                jsonString = out.toString(Charsets.UTF_8.name()),
                customerCount = summary.customerCount,
                transactionCount = summary.transactionCount,
                hasUserProfile = true,
                imageCount = summary.imageCount,
                totalBalance = summary.totalBalance
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting full backup package to JSON: ${e.message}", e)
            BackupExportPackage(jsonString = "", customerCount = 0, transactionCount = 0, hasUserProfile = false)
        }
    }

    internal fun countImageTokens(
        multiPathString: String?,
        existingFileCheck: (String) -> Boolean = { true }
    ): Int {
        if (multiPathString.isNullOrBlank()) return 0
        return multiPathString.split(Regex("[|,]"))
            .map { it.trim() }
            .filter { it.isNotBlank() && (it.startsWith("content://") || existingFileCheck(it)) }
            .size
    }

    internal fun computeLedgerSummaryFromRecords(
        customers: List<CustomerEntity>,
        transactions: List<TransactionEntity>,
        expenses: List<MonthlyExpenseEntity>,
        hasProfileAvatar: Boolean = false,
        existingFileCheck: (String) -> Boolean = { true }
    ): BackupLedgerSummary {
        val txByCustomer = transactions.groupBy { it.customerId }
        var receive = 0.0
        var pay = 0.0
        var imageTotal = if (hasProfileAvatar) 1 else 0

        customers.forEach { customer ->
            imageTotal += countImageTokens(customer.profilePhotoUri, existingFileCheck)
            val custTxs = txByCustomer[customer.id].orEmpty()
            val paid = custTxs.filter { it.transactionType == "I_PAID" }.sumOf { it.amount }
            val received = custTxs.filter { it.transactionType == "I_RECEIVED" }.sumOf { it.amount }
            val net = paid - received
            val isDeduction = customer.name.contains("Deduction", ignoreCase = true)
            if (!isDeduction) {
                if (net > 0.0) receive += net else if (net < 0.0) pay += kotlin.math.abs(net)
            }
        }

        transactions.forEach { tx ->
            imageTotal += countImageTokens(tx.attachmentPath, existingFileCheck)
        }
        expenses.forEach { exp ->
            imageTotal += countImageTokens(exp.attachmentPath, existingFileCheck)
        }

        return BackupLedgerSummary(
            customerCount = customers.size,
            transactionCount = transactions.size,
            imageCount = imageTotal,
            totalBalance = receive - pay
        )
    }

    /**
     * SQL-first summary calculation for backup/restore pre-dialogs: zero full-table loads!
     */
    suspend fun computeCurrentLedgerSummary(context: Context): BackupLedgerSummary = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(context)
            val dash = db.customerDao().getDashboardSummaryTupleDirect()
            val txCount = db.transactionDao().getTransactionCountDirect()

            val userPrefs = context.getSharedPreferences("user_prefs", Context.MODE_PRIVATE)
            val savedProfileUri = userPrefs.getString("profile_image_uri", null)
            val fallbackAvatarFile = File(context.filesDir, "user_profile_avatar.jpg")
            val hasAvatar = (!savedProfileUri.isNullOrBlank() &&
                (savedProfileUri.startsWith("content://") || File(savedProfileUri).exists())) ||
                (fallbackAvatarFile.exists() && fallbackAvatarFile.length() > 0L)

            val fileCheck: (String) -> Boolean = { path -> File(path).exists() }
            var imageCount = if (hasAvatar) 1 else 0
            db.customerDao().getAllCustomerPhotoPathsDirect().forEach {
                imageCount += countImageTokens(it, fileCheck)
            }
            db.transactionDao().getAllTransactionAttachmentPathsDirect().forEach {
                imageCount += countImageTokens(it, fileCheck)
            }
            db.monthlyExpenseDao().getAllExpenseAttachmentPathsDirect().forEach {
                imageCount += countImageTokens(it, fileCheck)
            }

            BackupLedgerSummary(
                customerCount = dash.totalCustomersCount,
                transactionCount = txCount,
                imageCount = imageCount,
                totalBalance = dash.totalYouWillReceive - dash.totalYouNeedToPay
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error computing ledger summary: ${e.message}", e)
            BackupLedgerSummary()
        }
    }

    /**
     * Streaming JSON restore via android.util.JsonReader with 1,000-row batched Room transactions
     * and checkpointed resume support. Compatible with both v1.2 and v2 JSON schemas.
     */
    suspend fun importBackupFromStream(
        context: Context,
        inputStream: InputStream,
        sourceKey: String = "",
        resumeFromCheckpoint: Boolean = false,
        trackProgress: Boolean = false,
        preserveTimestamps: Boolean = false,
        onSettingsApplied: (suspend (Map<String, String>) -> Unit)? = null
    ): StreamingRestoreResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val custDao = db.customerDao()
        val txDao = db.transactionDao()
        val expDao = db.monthlyExpenseDao()
        val catDao = db.categoryDao()

        val checkpointOffsets = if (resumeFromCheckpoint && sourceKey.isNotBlank()) {
            getRestoreCheckpointOffset(context, sourceKey)
        } else {
            clearRestoreCheckpoint(context)
            null
        }
        val skipCustRows = checkpointOffsets?.first ?: 0
        val skipTxRows = checkpointOffsets?.second ?: 0

        if (trackProgress) {
            transferCancelled.set(false)
            _transferProgressFlow.value = BackupTransferProgress(
                isActive = true,
                isExport = false,
                phase = if (checkpointOffsets != null) "Resuming restore..." else "Reading backup stream...",
                processedRows = 0,
                totalRows = 0,
                canCancel = true
            )
        }

        // Compact in-memory lookup maps for customer dedupe (only strings -> Long, zero Entity/comment overhead)
        val existingByNameLower = HashMap<String, Long>()
        val existingByMobile = HashMap<String, Long>()
        val existingPhotosMissing = HashSet<Long>()
        var lastSeedCustId = 0L
        while (true) {
            val chunk = custDao.getCustomersChunk(lastSeedCustId, STREAM_CHUNK_SIZE)
            if (chunk.isEmpty()) break
            for (c in chunk) {
                val n = c.name.trim().lowercase(Locale.ROOT)
                if (n.isNotEmpty()) existingByNameLower.putIfAbsent(n, c.id)
                val m = c.mobileNumber.trim()
                if (m.isNotEmpty()) existingByMobile.putIfAbsent(m, c.id)
                if (c.profilePhotoUri.isNullOrBlank()) existingPhotosMissing.add(c.id)
            }
            lastSeedCustId = chunk.last().id
        }

        val hasExistingTxs = txDao.getTransactionCountDirect() > 0
        val idMap = HashMap<Long, Long>()
        var customersAdded = 0
        var transactionsAdded = 0
        var expensesAdded = 0
        var customersSeen = 0
        var transactionsSeen = 0
        var totalProcessed = 0
        var profilePayload: StreamingProfilePayload? = null

        fun JsonReader.nextStringOrEmpty(): String {
            return when (peek()) {
                JsonToken.NULL -> {
                    nextNull()
                    ""
                }
                JsonToken.NUMBER, JsonToken.STRING -> {
                    val s = nextString()
                    if (s.equals("null", ignoreCase = true)) "" else s
                }
                JsonToken.BOOLEAN -> nextBoolean().toString()
                else -> {
                    skipValue()
                    ""
                }
            }
        }

        fun JsonReader.nextLongOr(defaultVal: Long): Long {
            return when (peek()) {
                JsonToken.NULL -> {
                    nextNull()
                    defaultVal
                }
                JsonToken.NUMBER -> nextLong()
                JsonToken.STRING -> nextString().toLongOrNull() ?: defaultVal
                else -> {
                    skipValue()
                    defaultVal
                }
            }
        }

        fun JsonReader.nextDoubleOr(defaultVal: Double): Double {
            return when (peek()) {
                JsonToken.NULL -> {
                    nextNull()
                    defaultVal
                }
                JsonToken.NUMBER -> nextDouble()
                JsonToken.STRING -> nextString().toDoubleOrNull() ?: defaultVal
                else -> {
                    skipValue()
                    defaultVal
                }
            }
        }

        fun JsonReader.nextBooleanOr(defaultVal: Boolean): Boolean {
            return when (peek()) {
                JsonToken.NULL -> {
                    nextNull()
                    defaultVal
                }
                JsonToken.BOOLEAN -> nextBoolean()
                JsonToken.STRING -> nextString().toBooleanStrictOrNull() ?: defaultVal
                JsonToken.NUMBER -> nextInt() != 0
                else -> {
                    skipValue()
                    defaultVal
                }
            }
        }

        fun JsonReader.readBase64ArrayToLocalPaths(subDir: String): String? {
            if (peek() == JsonToken.NULL) {
                nextNull()
                return null
            }
            val saved = mutableListOf<String>()
            beginArray()
            while (hasNext()) {
                val b64 = nextStringOrEmpty().trim()
                if (b64.isNotBlank()) {
                    ImageUtils.compressAndSaveImage(context, b64, subDir)?.let { saved.add(it) }
                }
            }
            endArray()
            return if (saved.isNotEmpty()) saved.joinToString("|") else null
        }

        val reader = JsonReader(BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 65536))
        reader.isLenient = true

        try {
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "userProfile" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            var pName = ""
                            var pBiz = ""
                            var pPhone = ""
                            var pEmail = ""
                            var pImg: String? = null
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "name" -> pName = reader.nextStringOrEmpty()
                                    "businessName" -> pBiz = reader.nextStringOrEmpty()
                                    "phone" -> pPhone = reader.nextStringOrEmpty()
                                    "email" -> pEmail = reader.nextStringOrEmpty()
                                    "profileImageBase64" -> pImg = reader.nextStringOrEmpty().ifBlank { null }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                            profilePayload = StreamingProfilePayload(pName, pBiz, pPhone, pEmail, pImg)
                        }
                    }

                    "appSettings" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            val settingsMap = mutableMapOf<String, String>()
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val k = reader.nextName()
                                settingsMap[k] = reader.nextStringOrEmpty()
                            }
                            reader.endObject()
                            settingsMap["themeMode"]?.takeIf { it.isNotBlank() }?.let { themeStr ->
                                runCatching { ThemeMode.valueOf(themeStr) }.getOrNull()?.let { mode ->
                                    AppPreferencesManager.setThemeMode(context, mode)
                                }
                            }
                            settingsMap["language"]?.takeIf { it.isNotBlank() }?.let { langStr ->
                                AppPreferencesManager.setLanguage(context, langStr)
                            }
                            val h = settingsMap["dueReminderHour"]?.toIntOrNull()
                            val m = settingsMap["dueReminderMinute"]?.toIntOrNull()
                            if (h != null && m != null) {
                                AppPreferencesManager.setDueReminderTime(context, h, m)
                            }
                            settingsMap["notificationsEnabled"]?.toBooleanStrictOrNull()?.let {
                                AppPreferencesManager.setNotificationsEnabled(context, it)
                            }
                            settingsMap["autoDueSmsEnabled"]?.toBooleanStrictOrNull()?.let {
                                AppPreferencesManager.setAutoDueSmsEnabled(context, it)
                            }
                            settingsMap["driveAutoBackupEnabled"]?.toBooleanStrictOrNull()?.let {
                                AppPreferencesManager.setDriveAutoBackupEnabled(context, it)
                            }
                            settingsMap["autoLockTimeoutSeconds"]?.toLongOrNull()?.let { sec ->
                                SecurityVault.setAutoLockTimeoutSeconds(context, sec)
                            }
                            settingsMap["hideRecentsPreview"]?.toBooleanStrictOrNull()?.let { hide ->
                                SecurityVault.setHideRecentsPreview(context, hide)
                            }
                            settingsMap["blockScreenshots"]?.toBooleanStrictOrNull()?.let { blk ->
                                SecurityVault.setBlockScreenshots(context, blk)
                            }
                            onSettingsApplied?.invoke(settingsMap)
                        }
                    }

                    "customers" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            reader.beginArray()
                            val pendingBatch = ArrayList<Pair<Long, CustomerEntity>>(STREAM_CHUNK_SIZE)
                            val photoUpdates = ArrayList<Pair<Long, String>>()

                            suspend fun flushCustomerBatch() {
                                if (pendingBatch.isEmpty() && photoUpdates.isEmpty()) return
                                db.withTransaction {
                                    for ((oldId, entity) in pendingBatch) {
                                        val insertedId = custDao.insertCustomer(entity)
                                        if (oldId != 0L) idMap[oldId] = insertedId
                                        val norm = entity.name.trim().lowercase(Locale.ROOT)
                                        if (norm.isNotEmpty()) existingByNameLower[norm] = insertedId
                                        val mob = entity.mobileNumber.trim()
                                        if (mob.isNotEmpty()) existingByMobile[mob] = insertedId
                                        customersAdded++
                                    }
                                    for ((custId, photoPath) in photoUpdates) {
                                        custDao.getCustomerByIdDirect(custId)?.let { existing ->
                                            custDao.updateCustomer(existing.copy(profilePhotoUri = photoPath))
                                        }
                                        existingPhotosMissing.remove(custId)
                                    }
                                }
                                pendingBatch.clear()
                                photoUpdates.clear()
                                saveRestoreCheckpoint(context, sourceKey, customersSeen, transactionsSeen)
                            }

                            val customerFallbackNow = System.currentTimeMillis()
                            while (reader.hasNext()) {
                                if (trackProgress && transferCancelled.get()) {
                                    flushCustomerBatch()
                                    throw CancellationException("Restore paused")
                                }
                                var oldId = 0L
                                var nameVal = ""
                                var mobileVal = ""
                                var addressVal = ""
                                var emailVal = ""
                                var notesVal = ""
                                var rawPhotoUri = ""
                                var photoListPath: String? = null
                                var photoSingleBase64 = ""
                                var collectTodayVal = false
                                var dueDateVal = 0L
                                var createdTsVal = 0L
                                var lastUpdatedVal = customerFallbackNow
                                var reminderEnabledVal = true

                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "id" -> oldId = reader.nextLongOr(0L)
                                        "name" -> nameVal = reader.nextStringOrEmpty().trim()
                                        "mobileNumber" -> mobileVal = reader.nextStringOrEmpty().trim()
                                        "address" -> addressVal = reader.nextStringOrEmpty()
                                        "email" -> emailVal = reader.nextStringOrEmpty()
                                        "notes" -> notesVal = reader.nextStringOrEmpty()
                                        "profilePhotoUri" -> rawPhotoUri = reader.nextStringOrEmpty().trim()
                                        "profilePhotoBase64List" -> photoListPath = reader.readBase64ArrayToLocalPaths("profile_photos")
                                        "profilePhotoBase64" -> photoSingleBase64 = reader.nextStringOrEmpty().trim()
                                        "collectToday" -> collectTodayVal = reader.nextBooleanOr(false)
                                        "collectDueDate" -> dueDateVal = reader.nextLongOr(0L)
                                        "createdTimestamp" -> createdTsVal = reader.nextLongOr(0L)
                                        "lastUpdatedTimestamp" -> lastUpdatedVal = reader.nextLongOr(System.currentTimeMillis())
                                        "reminderEnabled" -> reminderEnabledVal = reader.nextBooleanOr(true)
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()

                                customersSeen++
                                if (nameVal.isBlank()) continue

                                val existingId = existingByNameLower[nameVal.lowercase(Locale.ROOT)]
                                    ?: mobileVal.takeIf { it.isNotBlank() }?.let { existingByMobile[it] }

                                // If resuming past already-committed customers, still rebuild idMap
                                if (customersSeen <= skipCustRows && existingId != null) {
                                    if (oldId != 0L) idMap[oldId] = existingId
                                    continue
                                }

                                val restoredPhotoUri = photoListPath
                                    ?: photoSingleBase64.takeIf { it.isNotBlank() }?.let {
                                        ImageUtils.compressAndSaveImage(context, it, "profile_photos")
                                    }
                                    ?: rawPhotoUri.takeIf { it.isNotBlank() && File(it).exists() }

                                if (existingId != null) {
                                    if (oldId != 0L) idMap[oldId] = existingId
                                    if (existingPhotosMissing.contains(existingId) && restoredPhotoUri != null) {
                                        photoUpdates.add(existingId to restoredPhotoUri)
                                    }
                                } else {
                                    val entity = CustomerEntity(
                                        name = nameVal,
                                        mobileNumber = mobileVal,
                                        address = addressVal,
                                        email = emailVal,
                                        notes = notesVal,
                                        profilePhotoUri = restoredPhotoUri,
                                        collectToday = collectTodayVal,
                                        collectDueDate = if (dueDateVal > 0L) dueDateVal else null,
                                        createdTimestamp = if (createdTsVal > 0L) createdTsVal else lastUpdatedVal,
                                        lastUpdatedTimestamp = lastUpdatedVal,
                                        reminderEnabled = reminderEnabledVal
                                    )
                                    pendingBatch.add(oldId to entity)
                                }

                                totalProcessed++
                                if (pendingBatch.size + photoUpdates.size >= STREAM_CHUNK_SIZE) {
                                    flushCustomerBatch()
                                    if (trackProgress) {
                                        _transferProgressFlow.value = _transferProgressFlow.value.copy(
                                            phase = "Restoring customers ($customersSeen processed)...",
                                            processedRows = totalProcessed
                                        )
                                    }
                                }
                            }
                            flushCustomerBatch()
                            reader.endArray()
                        }
                    }

                    "transactions" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            reader.beginArray()
                            val txBatch = ArrayList<TransactionEntity>(BULK_TX_CHUNK_SIZE)
                            val touchedCustomerIds = HashSet<Long>()
                            data class TxDedupeKey(
                                val customerId: Long,
                                val type: String,
                                val cents: Long,
                                val date: Long,
                                val comment: String
                            )
                            val batchSeenKeys = HashSet<TxDedupeKey>(BULK_TX_CHUNK_SIZE * 2)

                            suspend fun flushTxBatch() {
                                if (txBatch.isEmpty()) return
                                val writable = db.openHelper.writableDatabase
                                writable.beginTransaction()
                                try {
                                    val stmt = writable.compileStatement(
                                        "INSERT OR REPLACE INTO transactions(customerId, transactionType, amount, dateTimestamp, comment, category, attachmentPath, paymentMode, status, synced) VALUES (?,?,?,?,?,?,?,?,?,?)"
                                    )
                                    try {
                                        for (tx in txBatch) {
                                            stmt.clearBindings()
                                            stmt.bindLong(1, tx.customerId)
                                            stmt.bindString(2, tx.transactionType)
                                            stmt.bindDouble(3, tx.amount)
                                            stmt.bindLong(4, tx.dateTimestamp)
                                            stmt.bindString(5, tx.comment)
                                            stmt.bindString(6, tx.category)
                                            if (tx.attachmentPath != null) {
                                                stmt.bindString(7, tx.attachmentPath)
                                            } else {
                                                stmt.bindNull(7)
                                            }
                                            stmt.bindString(8, tx.paymentMode)
                                            stmt.bindString(9, tx.status)
                                            stmt.bindLong(10, if (tx.synced) 1L else 0L)
                                            stmt.executeInsert()
                                        }
                                    } finally {
                                        stmt.close()
                                    }
                                    writable.setTransactionSuccessful()
                                    transactionsAdded += txBatch.size
                                } finally {
                                    writable.endTransaction()
                                }
                                txBatch.clear()
                                batchSeenKeys.clear()
                                if (sourceKey.isNotBlank()) {
                                    saveRestoreCheckpoint(context, sourceKey, customersSeen, transactionsSeen)
                                }
                            }

                            val txFallbackNow = System.currentTimeMillis()
                            while (reader.hasNext()) {
                                if (trackProgress && transferCancelled.get()) {
                                    flushTxBatch()
                                    throw CancellationException("Restore paused")
                                }
                                var oldCustId = 0L
                                var txType = "I_PAID"
                                var txAmount = 0.0
                                var txDate = txFallbackNow
                                var txComment = ""
                                var txCategory = "General"
                                var txPaymentMode = "CASH"
                                var txStatus = "COMPLETED"
                                var rawAttachPath = ""
                                var attachListPath: String? = null
                                var attachSingleBase64 = ""

                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "customerId" -> oldCustId = reader.nextLongOr(0L)
                                        "transactionType" -> txType = reader.nextStringOrEmpty().ifBlank { "I_PAID" }
                                        "amount" -> txAmount = reader.nextDoubleOr(0.0)
                                        "dateTimestamp" -> txDate = reader.nextLongOr(System.currentTimeMillis())
                                        "comment" -> txComment = reader.nextStringOrEmpty().trim()
                                        "category" -> txCategory = reader.nextStringOrEmpty().ifBlank { "General" }
                                        "paymentMode" -> txPaymentMode = reader.nextStringOrEmpty().ifBlank { "CASH" }
                                        "status" -> txStatus = reader.nextStringOrEmpty().ifBlank { "COMPLETED" }
                                        "attachmentPath" -> rawAttachPath = reader.nextStringOrEmpty().trim()
                                        "attachmentBase64List" -> attachListPath = reader.readBase64ArrayToLocalPaths("attachments")
                                        "attachmentBase64" -> attachSingleBase64 = reader.nextStringOrEmpty().trim()
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()

                                transactionsSeen++
                                if (transactionsSeen <= skipTxRows) continue

                                val targetCustId = idMap[oldCustId] ?: oldCustId
                                if (targetCustId <= 0L) continue

                                val localKey = TxDedupeKey(
                                    customerId = targetCustId,
                                    type = txType,
                                    cents = (txAmount * 100).toLong(),
                                    date = txDate,
                                    comment = txComment
                                )
                                if (!batchSeenKeys.add(localKey)) continue

                                if (hasExistingTxs) {
                                    val dupId = txDao.findDuplicateTransactionDirect(
                                        customerId = targetCustId,
                                        txType = txType,
                                        amount = txAmount,
                                        dateTimestamp = txDate,
                                        comment = txComment
                                    )
                                    if (dupId != null) continue
                                }

                                val restoredAttachPath = attachListPath
                                    ?: attachSingleBase64.takeIf { it.isNotBlank() }?.let {
                                        ImageUtils.compressAndSaveImage(context, it, "attachments")
                                    }
                                    ?: rawAttachPath.takeIf { it.isNotBlank() && File(it).exists() }

                                txBatch.add(
                                    TransactionEntity(
                                        customerId = targetCustId,
                                        transactionType = txType,
                                        amount = txAmount,
                                        dateTimestamp = txDate,
                                        comment = txComment,
                                        category = txCategory,
                                        paymentMode = txPaymentMode,
                                        status = txStatus,
                                        attachmentPath = restoredAttachPath
                                    )
                                )
                                touchedCustomerIds.add(targetCustId)
                                totalProcessed++

                                if (txBatch.size >= BULK_TX_CHUNK_SIZE) {
                                    flushTxBatch()
                                    if (trackProgress) {
                                        _transferProgressFlow.value = _transferProgressFlow.value.copy(
                                            phase = "Restoring transactions ($transactionsSeen processed)...",
                                            processedRows = totalProcessed
                                        )
                                    }
                                }
                            }
                            flushTxBatch()
                            db.invalidationTracker.refreshVersionsAsync()
                            if (!preserveTimestamps && touchedCustomerIds.isNotEmpty()) {
                                val now = System.currentTimeMillis()
                                db.withTransaction {
                                    touchedCustomerIds.forEach { cId ->
                                        custDao.updateLastUpdatedTimestamp(cId, now)
                                    }
                                }
                            }
                            reader.endArray()
                        }
                    }

                    "monthlyExpenses" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            reader.beginArray()
                            val expBatch = ArrayList<MonthlyExpenseEntity>(STREAM_CHUNK_SIZE)
                            val hasExistingExp = expDao.getExpenseCountDirect() > 0

                            suspend fun flushExpBatch() {
                                if (expBatch.isEmpty()) return
                                db.withTransaction {
                                    expDao.insertExpenses(expBatch)
                                    expensesAdded += expBatch.size
                                }
                                expBatch.clear()
                            }

                            while (reader.hasNext()) {
                                if (trackProgress && transferCancelled.get()) {
                                    flushExpBatch()
                                    throw CancellationException("Restore paused")
                                }
                                var monthYear = ""
                                var title = ""
                                var category = "General"
                                var amount = 0.0
                                var dateTimestamp = System.currentTimeMillis()
                                var notes = ""
                                var rawAttach = ""
                                var attachListPath: String? = null
                                var attachSingleBase64 = ""

                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "monthYear" -> monthYear = reader.nextStringOrEmpty()
                                        "title" -> title = reader.nextStringOrEmpty().trim()
                                        "category" -> category = reader.nextStringOrEmpty().ifBlank { "General" }
                                        "amount" -> amount = reader.nextDoubleOr(0.0)
                                        "dateTimestamp" -> dateTimestamp = reader.nextLongOr(System.currentTimeMillis())
                                        "notes" -> notes = reader.nextStringOrEmpty()
                                        "attachmentPath" -> rawAttach = reader.nextStringOrEmpty().trim()
                                        "attachmentBase64List" -> attachListPath = reader.readBase64ArrayToLocalPaths("attachments")
                                        "attachmentBase64" -> attachSingleBase64 = reader.nextStringOrEmpty().trim()
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()

                                if (title.isBlank() || amount <= 0.0) continue
                                if (hasExistingExp && expDao.findDuplicateExpenseDirect(monthYear, title, amount) != null) {
                                    continue
                                }

                                val restoredAttachPath = attachListPath
                                    ?: attachSingleBase64.takeIf { it.isNotBlank() }?.let {
                                        ImageUtils.compressAndSaveImage(context, it, "attachments")
                                    }
                                    ?: rawAttach.takeIf { it.isNotBlank() && File(it).exists() }

                                expBatch.add(
                                    MonthlyExpenseEntity(
                                        monthYear = monthYear,
                                        title = title,
                                        category = category,
                                        amount = amount,
                                        dateTimestamp = dateTimestamp,
                                        notes = notes,
                                        attachmentPath = restoredAttachPath
                                    )
                                )
                                if (expBatch.size >= STREAM_CHUNK_SIZE) {
                                    flushExpBatch()
                                }
                            }
                            flushExpBatch()
                            reader.endArray()
                        }
                    }

                    "categories" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            val existingCatNames = catDao.getAllCategoriesDirect()
                                .map { it.name.trim().lowercase(Locale.ROOT) }
                                .toHashSet()
                            val toInsert = mutableListOf<CategoryEntity>()
                            reader.beginArray()
                            while (reader.hasNext()) {
                                var catName = ""
                                var isCustom = false
                                var iconName = "Category"
                                var colorHex = "#2E7D32"
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "name" -> catName = reader.nextStringOrEmpty().trim()
                                        "isCustom" -> isCustom = reader.nextBooleanOr(false)
                                        "iconName" -> iconName = reader.nextStringOrEmpty().ifBlank { "Category" }
                                        "colorHex" -> colorHex = reader.nextStringOrEmpty().ifBlank { "#2E7D32" }
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                                if (catName.isNotBlank() && existingCatNames.add(catName.lowercase(Locale.ROOT))) {
                                    toInsert.add(
                                        CategoryEntity(
                                            name = catName,
                                            isCustom = isCustom,
                                            iconName = iconName,
                                            colorHex = colorHex
                                        )
                                    )
                                }
                            }
                            reader.endArray()
                            if (toInsert.isNotEmpty()) {
                                catDao.insertCategories(toInsert)
                            }
                        }
                    }

                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            clearRestoreCheckpoint(context)
            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress()
            }

            StreamingRestoreResult(
                success = true,
                customersAdded = customersAdded,
                transactionsAdded = transactionsAdded,
                expensesAdded = expensesAdded,
                profilePayload = profilePayload
            )
        } catch (ce: CancellationException) {
            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress(
                    isActive = false,
                    isExport = false,
                    cancelled = true,
                    canResume = sourceKey.isNotBlank(),
                    errorMessage = "Restore paused. Tap Resume to continue."
                )
            }
            StreamingRestoreResult(
                success = false,
                cancelled = true,
                customersAdded = customersAdded,
                transactionsAdded = transactionsAdded,
                expensesAdded = expensesAdded,
                errorMessage = "Restore cancelled"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Streaming backup restore failed: ${e.message}", e)
            if (trackProgress) {
                _transferProgressFlow.value = BackupTransferProgress(
                    isActive = false,
                    isExport = false,
                    canResume = sourceKey.isNotBlank() && getRestoreCheckpointOffset(context, sourceKey) != null,
                    errorMessage = e.localizedMessage ?: "Invalid backup JSON"
                )
            }
            StreamingRestoreResult(
                success = false,
                customersAdded = customersAdded,
                transactionsAdded = transactionsAdded,
                expensesAdded = expensesAdded,
                errorMessage = e.localizedMessage ?: "Invalid backup JSON"
            )
        } finally {
            try {
                reader.close()
            } catch (_: Exception) {
            }
        }
    }

    fun inspectBackupFile(file: File): BackupRestorePreview {
        if (!file.exists() || file.length() == 0L) {
            return BackupRestorePreview(isEncrypted = false)
        }
        return try {
            BufferedInputStream(FileInputStream(file), 65536).use { bis ->
                val inspection = EncryptedBackupCodec.inspectStream(bis)
                if (inspection.isEncrypted && inspection.header != null) {
                    val h = inspection.header
                    BackupRestorePreview(
                        isEncrypted = true,
                        header = h,
                        customerCount = h.customerCount,
                        transactionCount = h.transactionCount,
                        expenseCount = h.expenseCount,
                        imageCount = h.imageCount
                    )
                } else {
                    inspectPlainJsonPreview(file)
                }
            }
        } catch (_: Exception) {
            BackupRestorePreview(isEncrypted = false)
        }
    }

    private fun inspectPlainJsonPreview(file: File): BackupRestorePreview {
        var custCount = 0
        var txCount = 0
        var expCount = 0
        var profileName = ""
        var bizName = ""
        var appLock = false
        try {
            JsonReader(BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 65536)).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "userProfile" -> {
                            if (r.peek() == JsonToken.NULL) r.nextNull() else {
                                r.beginObject()
                                while (r.hasNext()) {
                                    when (r.nextName()) {
                                        "name" -> profileName = r.nextString()
                                        "businessName" -> bizName = r.nextString()
                                        else -> r.skipValue()
                                    }
                                }
                                r.endObject()
                            }
                        }
                        "appSettings" -> {
                            if (r.peek() == JsonToken.NULL) r.nextNull() else {
                                r.beginObject()
                                while (r.hasNext()) {
                                    when (r.nextName()) {
                                        "appLockEnabled" -> appLock = when (r.peek()) {
                                            JsonToken.BOOLEAN -> r.nextBoolean()
                                            JsonToken.STRING -> r.nextString().toBooleanStrictOrNull() ?: false
                                            else -> { r.skipValue(); false }
                                        }
                                        else -> r.skipValue()
                                    }
                                }
                                r.endObject()
                            }
                        }
                        "customers" -> {
                            if (r.peek() == JsonToken.NULL) r.nextNull() else {
                                r.beginArray()
                                while (r.hasNext()) { r.skipValue(); custCount++ }
                                r.endArray()
                            }
                        }
                        "transactions" -> {
                            if (r.peek() == JsonToken.NULL) r.nextNull() else {
                                r.beginArray()
                                while (r.hasNext()) { r.skipValue(); txCount++ }
                                r.endArray()
                            }
                        }
                        "monthlyExpenses" -> {
                            if (r.peek() == JsonToken.NULL) r.nextNull() else {
                                r.beginArray()
                                while (r.hasNext()) { r.skipValue(); expCount++ }
                                r.endArray()
                            }
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
        } catch (_: Exception) {
        }
        return BackupRestorePreview(
            isEncrypted = false,
            customerCount = custCount,
            transactionCount = txCount,
            expenseCount = expCount,
            profileName = profileName,
            businessName = bizName,
            appLockEnabled = appLock
        )
    }

    internal fun validatePlainBackupJsonFile(file: File): Pair<Boolean, String?> {
        if (!file.exists() || file.length() == 0L) return false to "Backup file is empty"
        var hasLedgerKey = false
        return try {
            JsonReader(BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 65536)).use { r ->
                r.isLenient = false
                r.beginObject()
                while (r.hasNext()) {
                    when (val k = r.nextName()) {
                        "version", "customers", "transactions", "monthlyExpenses", "userProfile", "appSettings" -> {
                            hasLedgerKey = true
                            r.skipValue()
                        }
                        else -> {
                            val _unused = k
                            r.skipValue()
                        }
                    }
                }
                r.endObject()
            }
            if (!hasLedgerKey) false to "File does not contain valid Daily Expense & Ledger data."
            else true to null
        } catch (e: Exception) {
            false to "Corrupted or truncated backup JSON (${e.localizedMessage ?: "parse error"})."
        }
    }

    suspend fun performAtomicRestoreFromFile(
        context: Context,
        sourceFile: File,
        secret: String? = null,
        unlockMode: EncryptedBackupCodec.UnlockMode? = null,
        replaceExistingData: Boolean = true,
        allowAccountMismatch: Boolean = false,
        sourceLabel: String = "Google Drive",
        trackProgress: Boolean = true,
        onApplyProfile: (StreamingProfilePayload) -> Unit = {}
    ): AtomicRestoreOutcome = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext AtomicRestoreOutcome.Failure("Backup file is missing or empty.")
        }

        val stagingPlainFile = File(context.cacheDir, "restore_staging_plain_${System.nanoTime()}.json")
        val preRestoreRollbackFile = File(context.cacheDir, "restore_rollback_safety_${System.nanoTime()}.json")
        var decOutcome: EncryptedBackupCodec.DecryptionOutcome? = null

        try {
            // Phase 1: Inspect and (if encrypted) decrypt + authenticate full stream in staging BEFORE touching live DB
            val inspection = BufferedInputStream(FileInputStream(sourceFile), 65536).use { bis ->
                EncryptedBackupCodec.inspectStream(bis)
            }

            val targetPlainFile: File
            if (inspection.isEncrypted) {
                val bf = SecurityVault.getBruteForceStatus(context)
                val waitMs = bf.remainingWaitMillis()
                if (waitMs > 0L) {
                    val waitSec = ((waitMs + 999L) / 1000L).coerceAtLeast(1L)
                    return@withContext AtomicRestoreOutcome.WrongCredentials(
                        message = if (bf.isHardLocked()) {
                            "Too many wrong attempts. Try again in ${(waitSec + 59) / 60} min."
                        } else {
                            "Please wait $waitSec seconds before trying again."
                        },
                        bruteForceStatus = bf
                    )
                }

                if (secret.isNullOrBlank()) {
                    return@withContext AtomicRestoreOutcome.Failure("Passphrase or recovery code required.")
                }

                val currentAccount = SecurityVault.getGoogleAccountState(context)
                val modeToTry = unlockMode ?: EncryptedBackupCodec.UnlockMode.PASSPHRASE
                decOutcome = try {
                    BufferedInputStream(FileInputStream(sourceFile), 65536).use { encIn ->
                        BufferedOutputStream(FileOutputStream(stagingPlainFile), 65536).use { plainOut ->
                            EncryptedBackupCodec.decryptStream(
                                encryptedInput = encIn,
                                plaintextOutput = plainOut,
                                secret = secret,
                                unlockMode = modeToTry,
                                expectedAccountEmailHash = currentAccount.emailHash,
                                allowAccountMismatch = allowAccountMismatch
                            )
                        }
                    }
                } catch (e: EncryptedBackupCodec.DecryptionFailure.WrongCredentials) {
                    val updatedBf = SecurityVault.recordVerificationAttempt(context, success = false)
                    return@withContext AtomicRestoreOutcome.WrongCredentials(
                        message = e.message ?: "Incorrect passphrase or recovery code.",
                        bruteForceStatus = updatedBf
                    )
                } catch (e: EncryptedBackupCodec.DecryptionFailure.AccountMismatch) {
                    return@withContext AtomicRestoreOutcome.AccountMismatch(e.expectedMaskedEmail)
                } catch (e: EncryptedBackupCodec.DecryptionFailure) {
                    return@withContext AtomicRestoreOutcome.Failure(
                        e.message ?: "Backup decryption failed. Existing data unchanged."
                    )
                }
                SecurityVault.recordVerificationAttempt(context, success = true)
                targetPlainFile = stagingPlainFile
            } else {
                targetPlainFile = sourceFile
            }

            // Phase 2: Pre-validate staging JSON structure before touching live DB or images
            val (validJson, validationErr) = validatePlainBackupJsonFile(targetPlainFile)
            if (!validJson) {
                return@withContext AtomicRestoreOutcome.Failure(validationErr ?: "Corrupted backup file.")
            }

            val db = AppDatabase.getDatabase(context)
            val hadExistingRows = db.customerDao().getCustomerCountDirect() > 0 ||
                db.transactionDao().getTransactionCountDirect() > 0 ||
                db.monthlyExpenseDao().getExpenseCountDirect() > 0

            if (replaceExistingData && hadExistingRows) {
                BufferedOutputStream(FileOutputStream(preRestoreRollbackFile), 65536).use { rbOut ->
                    exportBackupToStream(context, rbOut, trackProgress = false)
                    rbOut.flush()
                }
            }

            // Phase 3: Commit to live DB atomically with automatic rollback on unexpected write error
            if (replaceExistingData) {
                db.withTransaction {
                    db.transactionDao().deleteAllTransactions()
                    db.monthlyExpenseDao().deleteAllExpenses()
                    db.customerDao().deleteAllCustomers()
                }
            }

            var appLockWasEnabledInBackup = false
            val restoreResult = BufferedInputStream(FileInputStream(targetPlainFile), 65536).use { plainIn ->
                importBackupFromStream(
                    context = context,
                    inputStream = plainIn,
                    sourceKey = sourceFile.name,
                    resumeFromCheckpoint = false,
                    trackProgress = trackProgress,
                    preserveTimestamps = replaceExistingData,
                    onSettingsApplied = { settingsMap ->
                        appLockWasEnabledInBackup = settingsMap["appLockEnabled"]?.toBooleanStrictOrNull() ?: false
                    }
                )
            }

            if (!restoreResult.success) {
                if (preRestoreRollbackFile.exists() && preRestoreRollbackFile.length() > 0L) {
                    db.withTransaction {
                        db.transactionDao().deleteAllTransactions()
                        db.monthlyExpenseDao().deleteAllExpenses()
                        db.customerDao().deleteAllCustomers()
                    }
                    BufferedInputStream(FileInputStream(preRestoreRollbackFile), 65536).use { rbIn ->
                        importBackupFromStream(context, rbIn, preserveTimestamps = true)
                    }
                }
                return@withContext AtomicRestoreOutcome.Failure(
                    restoreResult.errorMessage ?: "Restore failed; existing data was preserved."
                )
            }

            restoreResult.profilePayload?.let { payload ->
                var avatarPath: String? = null
                if (!payload.profileImageBase64.isNullOrBlank()) {
                    avatarPath = ImageUtils.saveProfileAvatar(context, payload.profileImageBase64)
                }
                val userPrefs = context.getSharedPreferences("user_prefs", Context.MODE_PRIVATE)
                val editor = userPrefs.edit()
                if (payload.name.isNotBlank()) editor.putString("user_name", payload.name)
                if (payload.businessName.isNotBlank()) editor.putString("business_name", payload.businessName)
                if (payload.phone.isNotBlank()) editor.putString("user_phone", payload.phone)
                if (payload.email.isNotBlank()) editor.putString("user_email", payload.email)
                if (!avatarPath.isNullOrBlank()) editor.putString("profile_image_uri", avatarPath)
                editor.commit()
                onApplyProfile(payload)
            }

            decOutcome?.let { outcome ->
                SecurityVault.adoptEnvelopeAfterRestore(
                    context = context,
                    dekBytes = outcome.dekBytes,
                    header = outcome.header,
                    unlockPassphrase = if (unlockMode != EncryptedBackupCodec.UnlockMode.RECOVERY_CODE) secret else null,
                    unlockRecoveryCode = if (unlockMode == EncryptedBackupCodec.UnlockMode.RECOVERY_CODE) secret else null
                )
            }

            val finalSummary = computeCurrentLedgerSummary(context)
            val expCount = db.monthlyExpenseDao().getExpenseCountDirect()
            val verifiedSummary = SecurityVault.VerifiedRestoreSummary(
                timestampMillis = System.currentTimeMillis(),
                customerCount = finalSummary.customerCount,
                transactionCount = finalSummary.transactionCount,
                expenseCount = expCount,
                imageCount = finalSummary.imageCount,
                sourceLabel = sourceLabel,
                appLockPromptNeeded = appLockWasEnabledInBackup
            )
            SecurityVault.recordVerifiedRestore(context, verifiedSummary)
            SecurityVault.setOnboardingCompleted(context, true)

            AtomicRestoreOutcome.Success(
                customerCount = finalSummary.customerCount,
                transactionCount = finalSummary.transactionCount,
                expenseCount = expCount,
                imageCount = finalSummary.imageCount,
                profilePayload = restoreResult.profilePayload,
                appLockPromptNeeded = appLockWasEnabledInBackup,
                wasEncrypted = inspection.isEncrypted
            )
        } catch (e: EncryptedBackupCodec.DecryptionFailure) {
            Log.e(TAG, "Encrypted restore inspection/decrypt failed: ${e.message}", e)
            AtomicRestoreOutcome.Failure(e.message ?: "Backup could not be decrypted.")
        } catch (e: Exception) {
            Log.e(TAG, "Atomic restore failed: ${e.message}", e)
            AtomicRestoreOutcome.Failure(e.localizedMessage ?: "Restore failed safely.")
        } finally {
            decOutcome?.let { Pbkdf2Sha256.zeroize(it.dekBytes) }
            stagingPlainFile.delete()
            preRestoreRollbackFile.delete()
        }
    }

    suspend fun encryptExistingLocalBackups(context: Context): Int = withContext(Dispatchers.IO) {
        if (!SecurityVault.isProtectionConfigured(context)) return@withContext 0
        val encMaterial = SecurityVault.getEnvelopeMaterialForExport(context) ?: return@withContext 0
        var converted = 0
        try {
            val dir = getBackupDir(context)
            val files = dir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") } ?: emptyArray()
            for (file in files) {
                val preview = inspectBackupFile(file)
                if (!preview.isEncrypted && file.length() > 0L) {
                    val encTmp = File(dir, "${file.name}.enc.tmp")
                    try {
                        val header = EncryptedBackupCodec.BackupEnvelopeHeader(
                            iterations = encMaterial.kdfIterations,
                            saltPassphraseB64 = encMaterial.passphraseSaltB64,
                            wrappedDekByPassphraseB64 = encMaterial.wrappedDekByPassphraseB64,
                            saltRecoveryB64 = encMaterial.recoverySaltB64,
                            wrappedDekByRecoveryB64 = encMaterial.wrappedDekByRecoveryB64,
                            accountEmailHash = encMaterial.accountEmailHash,
                            maskedEmail = encMaterial.maskedEmail,
                            appVersionName = BuildConfig.VERSION_NAME,
                            appVersionCode = BuildConfig.VERSION_CODE.toLong(),
                            createdAt = file.lastModified(),
                            customerCount = preview.customerCount,
                            transactionCount = preview.transactionCount,
                            expenseCount = preview.expenseCount,
                            imageCount = preview.imageCount
                        )
                        BufferedInputStream(FileInputStream(file), 65536).use { input ->
                            BufferedOutputStream(FileOutputStream(encTmp), 65536).use { out ->
                                EncryptedBackupCodec.encryptStream(input, out, header, encMaterial.dekBytes)
                                out.flush()
                            }
                        }
                        if (encTmp.exists() && encTmp.length() > 0L) {
                            file.delete()
                            if (!encTmp.renameTo(file)) {
                                encTmp.copyTo(file, overwrite = true)
                                encTmp.delete()
                            }
                            converted++
                        }
                    } finally {
                        encTmp.delete()
                    }
                }
            }
        } finally {
            Pbkdf2Sha256.zeroize(encMaterial.dekBytes)
        }
        converted
    }

    suspend fun exportDatabaseToJson(context: Context): String = exportFullBackupPackage(context).jsonString

    fun performAutoBackupOnAppClose(context: Context) {
        if (!hasUnbackedChanges(context) && !hasPendingDriveBackup(context)) {
            return
        }
        backupScope.launch {
            try {
                executeAutoBackupPipeline(context)
            } catch (e: Exception) {
                Log.e(TAG, "Failed auto-backup on app close: ${e.message}", e)
            }
        }
    }

    /**
     * Streaming local daily backup directly to disk (encrypted when protection is configured, O(1) RAM).
     */
    suspend fun performDailyBackup(context: Context, trackProgress: Boolean = false): DailyBackupInfo? = withContext(Dispatchers.IO) {
        try {
            val dir = getBackupDir(context)
            val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
            val stagingFile = File(dir, "backup_${todayIso}.tmp")
            val targetFile = File(dir, "backup_$todayIso.json")

            val summary = exportBackupToFileSmart(
                context = context,
                targetFile = stagingFile,
                encryptIfConfigured = true,
                trackProgress = trackProgress
            ) ?: return@withContext null

            if (summary.customerCount < 0 || !stagingFile.exists() || stagingFile.length() == 0L) {
                stagingFile.delete()
                return@withContext null
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!stagingFile.renameTo(targetFile)) {
                stagingFile.copyTo(targetFile, overwrite = true)
                stagingFile.delete()
            }

            val now = System.currentTimeMillis()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_LOCAL_BACKUP_TIME, now)
                .apply()
            _lastLocalBackupTimeFlow.value = now

            cleanOldLocalBackups(dir)

            val backups = getDailyBackups(context)
            backups.find { it.fileName == targetFile.name } ?: backups.firstOrNull()
        } catch (ce: CancellationException) {
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to perform streaming local backup: ${e.message}", e)
            null
        }
    }

    fun performDailyBackup(context: Context, jsonString: String): DailyBackupInfo? {
        if (jsonString.isBlank()) return null
        return try {
            val dir = getBackupDir(context)
            val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
            val backupFile = File(dir, "backup_$todayIso.json")

            backupFile.writeText(jsonString, Charsets.UTF_8)
            val now = System.currentTimeMillis()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_LOCAL_BACKUP_TIME, now)
                .apply()
            _lastLocalBackupTimeFlow.value = now

            cleanOldLocalBackups(dir)

            val backups = getDailyBackups(context)
            backups.find { it.fileName == backupFile.name } ?: backups.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to perform local backup: ${e.message}", e)
            null
        }
    }

    fun performDriveAutoBackupFromFile(context: Context, sourceFile: File): Boolean {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return false
        val uriStr = getDriveFolderUri(context) ?: return false

        return try {
            val folderUri = Uri.parse(uriStr)
            var folder = DocumentFile.fromTreeUri(context, folderUri) ?: DocumentFile.fromSingleUri(context, folderUri)
            if (folder == null || !folder.exists() || !folder.canWrite()) {
                return false
            }

            if (folder.name != DEDICATED_FOLDER_NAME && folder.isDirectory) {
                val subfolder = folder.findFile(DEDICATED_FOLDER_NAME) ?: folder.createDirectory(DEDICATED_FOLDER_NAME)
                if (subfolder != null && subfolder.isDirectory) {
                    folder = subfolder
                }
            }

            val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
            val targetFileName = "backup_$todayIso.json"

            val existingTodayFile = folder.listFiles().firstOrNull {
                it.isFile && it.name == targetFileName
            }
            var targetDocFile: DocumentFile? = existingTodayFile ?: folder.createFile("application/json", targetFileName)
            if (targetDocFile == null) return false

            var writeStreamOpened = false
            context.contentResolver.openOutputStream(targetDocFile.uri, "wt")?.use { os ->
                BufferedInputStream(FileInputStream(sourceFile), 65536).use { bis ->
                    bis.copyTo(os, 65536)
                }
                os.flush()
                writeStreamOpened = true
            }
            if (!writeStreamOpened) {
                targetDocFile.delete()
                val fallbackFile = folder.createFile("application/json", targetFileName) ?: return false
                targetDocFile = fallbackFile
                context.contentResolver.openOutputStream(fallbackFile.uri, "w")?.use { os ->
                    BufferedInputStream(FileInputStream(sourceFile), 65536).use { bis ->
                        bis.copyTo(os, 65536)
                    }
                    os.flush()
                } ?: return false
            }

            val verifiedNonEmpty = targetDocFile.exists() && (
                targetDocFile.length() > 0L ||
                    (context.contentResolver.openInputStream(targetDocFile.uri)?.use { it.read() != -1 } == true)
            )
            if (!verifiedNonEmpty) return false

            enforceDriveSevenDayRotation(folder, targetFileName)

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_LAST_DRIVE_BACKUP_TIME, System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Drive Auto Backup (stream) failed: ${e.message}", e)
            false
        }
    }

    fun performDriveAutoBackup(context: Context, jsonString: String): Boolean {
        if (jsonString.isBlank()) return false
        val uriStr = getDriveFolderUri(context) ?: return false

        return try {
            val folderUri = Uri.parse(uriStr)
            var folder = DocumentFile.fromTreeUri(context, folderUri) ?: DocumentFile.fromSingleUri(context, folderUri)
            if (folder == null || !folder.exists() || !folder.canWrite()) {
                return false
            }

            if (folder.name != DEDICATED_FOLDER_NAME && folder.isDirectory) {
                val subfolder = folder.findFile(DEDICATED_FOLDER_NAME) ?: folder.createDirectory(DEDICATED_FOLDER_NAME)
                if (subfolder != null && subfolder.isDirectory) {
                    folder = subfolder
                }
            }

            val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
            val targetFileName = "backup_$todayIso.json"

            val existingTodayFile = folder.listFiles().firstOrNull {
                it.isFile && it.name == targetFileName
            }
            var targetDocFile: DocumentFile? = existingTodayFile ?: folder.createFile("application/json", targetFileName)
            if (targetDocFile == null) return false

            val payloadBytes = jsonString.toByteArray(Charsets.UTF_8)
            var writeStreamOpened = false
            context.contentResolver.openOutputStream(targetDocFile.uri, "wt")?.use { os ->
                os.write(payloadBytes)
                os.flush()
                writeStreamOpened = true
            }
            if (!writeStreamOpened) {
                targetDocFile.delete()
                val fallbackFile = folder.createFile("application/json", targetFileName) ?: return false
                targetDocFile = fallbackFile
                context.contentResolver.openOutputStream(fallbackFile.uri, "w")?.use { os ->
                    os.write(payloadBytes)
                    os.flush()
                } ?: return false
            }

            val verifiedNonEmpty = targetDocFile.exists() && (
                targetDocFile.length() > 0L ||
                    (context.contentResolver.openInputStream(targetDocFile.uri)?.use { it.read() != -1 } == true)
            )
            if (!verifiedNonEmpty) return false

            enforceDriveSevenDayRotation(folder, targetFileName)

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_LAST_DRIVE_BACKUP_TIME, System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Drive Auto Backup failed: ${e.message}", e)
            false
        }
    }

    fun enforceDriveSevenDayRotation(folder: DocumentFile, currentFileName: String? = null) {
        try {
            val allBackupFiles = folder.listFiles().filter {
                it.isFile && (it.name?.startsWith("backup_") == true || it.name?.endsWith(".json") == true)
            }

            val sortedFilesNewestFirst = allBackupFiles.sortedWith(
                compareByDescending<DocumentFile> { doc ->
                    val name = doc.name.orEmpty()
                    if (name.startsWith("backup_") && name.endsWith(".json")) {
                        name.removePrefix("backup_").removeSuffix(".json")
                    } else {
                        String.format(Locale.US, "%020d", doc.lastModified())
                    }
                }.thenByDescending { it.lastModified() }
            )

            if (sortedFilesNewestFirst.size > MAX_DRIVE_BACKUP_DAYS) {
                val filesToDelete = sortedFilesNewestFirst.drop(MAX_DRIVE_BACKUP_DAYS)
                filesToDelete.forEach { oldFile ->
                    if (oldFile.name != currentFileName) {
                        oldFile.delete()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error enforcing 7-Day Drive backup rotation: ${e.message}")
        }
    }

    private fun cleanOldLocalBackups(dir: File) {
        val files = dir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") } ?: return
        if (files.size > MAX_LOCAL_BACKUP_COPIES) {
            val sortedOldestFirst = files.sortedBy { it.lastModified() }
            val filesToDeleteCount = sortedOldestFirst.size - MAX_LOCAL_BACKUP_COPIES
            for (i in 0 until filesToDeleteCount) {
                sortedOldestFirst[i].delete()
            }
        }
    }

    fun isBackupNeededToday(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastDate = prefs.getString(KEY_LAST_BACKUP_DATE, "") ?: ""
        val todayIso = LedgerDateFormatter.formatIsoDate(System.currentTimeMillis())
        return lastDate != todayIso || hasUnbackedChanges(context) || hasPendingDriveBackup(context)
    }
}
