// Do not change applicationId or signing.
package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.flatMap
import androidx.paging.insertSeparators
import androidx.paging.map
import com.example.data.*
import com.example.ui.gallery.CustomerGalleryItem
import com.example.utils.BackupManager
import com.example.utils.LedgerDateFormatter
import com.example.utils.PdfDateFilterMode
import com.example.utils.PdfReportExporter
import com.example.utils.SummaryAnchor
import com.example.utils.SummaryGranularity
import com.example.utils.SummaryPeriodHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*

import com.example.security.DriveBackupMetadata
import com.example.security.EncryptedBackupCodec
import com.example.security.GoogleDriveCloudClient
import com.example.security.SecurityVault
import com.example.utils.PdfImportEngine
import com.example.utils.PdfImportEngine.MultiPdfImportSummary
import com.example.domain.pdf.PdfPreviewItem
import com.example.domain.pdf.PreviewTransaction

enum class CustomerFilter {
    ALL, YOU_GET, YOU_GIVE, COLLECT_TODAY, SETTLED
}

data class CustomerBalanceSummary(
    val customer: CustomerEntity,
    val totalPaid: Double,     // I Paid (You gave to customer)
    val totalReceived: Double, // I Received (Customer paid you)
    val netBalance: Double,    // totalPaid - totalReceived (Positive = YOU GET, Negative = YOU GIVE)
    val lastTransactionDate: Long?,
    val transactionComments: List<String> = emptyList(),
    val transactionAmounts: List<Double> = emptyList()
)

data class DashboardSummary(
    val totalYouWillReceive: Double = 0.0,
    val totalYouNeedToPay: Double = 0.0,
    val totalExpenses: Double = 0.0,
    val totalBalance: Double = 0.0,
    val totalCustomersCount: Int = 0
)

data class RecentTransactionEntry(
    val transaction: TransactionEntity,
    val customer: CustomerEntity
)

data class PdfImportProgressState(
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentCustomerName: String = ""
)

data class SummaryChartPoint(
    val bucketKey: String,
    val xLabel: String,
    val fullLabel: String,
    val totalPaid: Double,
    val totalReceived: Double,
    val netChange: Double,
    val cumulativeBalance: Double,
    val entryCount: Int,
    val isCurrentOrSelected: Boolean = false,
    val isHighest: Boolean = false,
    val isLowest: Boolean = false
)

data class SummaryPeriodOverview(
    val totalPaid: Double = 0.0,
    val totalReceived: Double = 0.0,
    val netBalance: Double = 0.0,
    val entryCount: Int = 0,
    val customerCount: Int = 0,
    val highestLabel: String? = null,
    val highestAmount: Double = 0.0
)

data class SummaryChartUiState(
    val isLoading: Boolean = true,
    val granularity: SummaryGranularity = SummaryGranularity.MONTHLY,
    val anchor: SummaryAnchor = SummaryAnchor.today(),
    val periodLabel: String = "",
    val canStepForward: Boolean = false,
    val overview: SummaryPeriodOverview = SummaryPeriodOverview(),
    val points: List<SummaryChartPoint> = emptyList(),
    val selectedBucketKey: String? = null,
    val drillDownBucketKey: String? = null,
    val drillDownLabel: String? = null
)

data class SummaryTopOverviewState(
    val selectedTab: Int = 0, // 0=Overall(Today/ThisMonth/ThisYear), 1=Daily, 2=Monthly, 3=Yearly
    val anchor: SummaryAnchor = SummaryAnchor.today(),
    val dailyTotals: SummaryPeriodTotalsTuple = SummaryPeriodTotalsTuple(0.0, 0.0, 0, 0),
    val monthlyTotals: SummaryPeriodTotalsTuple = SummaryPeriodTotalsTuple(0.0, 0.0, 0, 0),
    val yearlyTotals: SummaryPeriodTotalsTuple = SummaryPeriodTotalsTuple(0.0, 0.0, 0, 0)
)

sealed class SummaryEntryListItem {
    data class GroupHeader(
        val groupKey: String,
        val title: String,
        val granularity: SummaryGranularity
    ) : SummaryEntryListItem()

    data class EntryRow(
        val tuple: SummaryTransactionTuple
    ) : SummaryEntryListItem()
}

class DailyExpenseViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: DailyExpenseRepository

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _dailyBackupsList = MutableStateFlow<List<com.example.utils.DailyBackupInfo>>(emptyList())
    val dailyBackupsList: StateFlow<List<com.example.utils.DailyBackupInfo>> = _dailyBackupsList.asStateFlow()

    private val _driveBackupsList = MutableStateFlow<List<com.example.utils.DriveBackupInfo>>(emptyList())
    val driveBackupsList: StateFlow<List<com.example.utils.DriveBackupInfo>> = _driveBackupsList.asStateFlow()

    val driveFolderName: StateFlow<String?> = com.example.utils.BackupManager.driveFolderNameFlow

    val hasPendingDriveBackup: StateFlow<Boolean> = com.example.utils.BackupManager.pendingDriveBackupFlow

    val backupStatus: StateFlow<com.example.utils.DriveBackupStatus> = com.example.utils.BackupManager.backupStatusFlow

    val isNetworkOnline: StateFlow<Boolean> = com.example.utils.BackupManager.isOnlineFlow
    val lastLocalBackupTime: StateFlow<Long> = com.example.utils.BackupManager.lastLocalBackupTimeFlow

    data class PendingProfileRestore(
        val name: String,
        val businessName: String,
        val phone: String,
        val email: String,
        val profileImageBase64: String?
    )

    data class FullBackupRestoreSummary(
        val success: Boolean,
        val customersAdded: Int = 0,
        val transactionsAdded: Int = 0,
        val expensesAdded: Int = 0,
        val hasProfileInBackup: Boolean = false,
        val errorMessage: String? = null,
        val totalCustomers: Int = 0,
        val totalTransactions: Int = 0,
        val totalImages: Int = 0,
        val totalBalance: Double = 0.0
    )

    val backupTransferProgress: StateFlow<BackupManager.BackupTransferProgress> =
        BackupManager.transferProgressFlow

    private val _pendingProfileRestore = MutableStateFlow<PendingProfileRestore?>(null)
    val pendingProfileRestore: StateFlow<PendingProfileRestore?> = _pendingProfileRestore.asStateFlow()

    private var lastCancelledRestoreRetry: (() -> Unit)? = null

    fun refreshDailyBackupsList() {
        viewModelScope.launch(Dispatchers.IO) {
            BackupManager.refreshBackupStatus(getApplication())
            val list = BackupManager.getDailyBackups(getApplication())
            _dailyBackupsList.value = list
            val driveList = BackupManager.getDriveBackups(getApplication())
            _driveBackupsList.value = driveList
            BackupManager.refreshBackupStatus(getApplication())
        }
    }

    fun refreshDriveBackupsList() {
        viewModelScope.launch(Dispatchers.IO) {
            BackupManager.refreshBackupStatus(getApplication())
            val list = BackupManager.getDriveBackups(getApplication())
            _driveBackupsList.value = list
            BackupManager.refreshBackupStatus(getApplication())
        }
    }

    fun saveDriveFolderUri(uri: android.net.Uri) {
        BackupManager.saveDriveFolderUri(getApplication(), uri)
        refreshDriveBackupsList()
    }

    fun clearDriveFolderUri() {
        BackupManager.clearDriveFolderUri(getApplication())
        refreshDriveBackupsList()
    }

    fun cancelBackupOrRestore() {
        BackupManager.cancelActiveTransfer()
    }

    fun dismissBackupProgress() {
        BackupManager.dismissTransferProgress()
    }

    fun resumeLastBackupRestore() {
        lastCancelledRestoreRetry?.invoke()
    }

    data class PendingEncryptedRestore(
        val stagedFile: File,
        val deleteAfterUse: Boolean,
        val preview: BackupManager.BackupRestorePreview,
        val sourceLabel: String,
        val defaultReplaceExisting: Boolean,
        val onComplete: (FullBackupRestoreSummary) -> Unit
    )

    private val _pendingEncryptedRestore = MutableStateFlow<PendingEncryptedRestore?>(null)
    val pendingEncryptedRestore: StateFlow<PendingEncryptedRestore?> = _pendingEncryptedRestore.asStateFlow()

    private val _cloudBackupsList = MutableStateFlow<List<DriveBackupMetadata>>(emptyList())
    val cloudBackupsList: StateFlow<List<DriveBackupMetadata>> = _cloudBackupsList.asStateFlow()

    private val _cloudBackupsLoading = MutableStateFlow(false)
    val cloudBackupsLoading: StateFlow<Boolean> = _cloudBackupsLoading.asStateFlow()

    private val _cloudBackupsError = MutableStateFlow<String?>(null)
    val cloudBackupsError: StateFlow<String?> = _cloudBackupsError.asStateFlow()

    private val _isDbEmptyOnStartup = MutableStateFlow<Boolean?>(null)
    val isDbEmptyOnStartup: StateFlow<Boolean?> = _isDbEmptyOnStartup.asStateFlow()

    fun dismissPendingEncryptedRestore() {
        val pending = _pendingEncryptedRestore.value
        if (pending != null && pending.deleteAfterUse) {
            runCatching { pending.stagedFile.delete() }
        }
        _pendingEncryptedRestore.value = null
    }

    fun refreshDatabaseEmptyCheck() {
        viewModelScope.launch(Dispatchers.IO) {
            val empty = isDatabaseEmptyDirect()
            _isDbEmptyOnStartup.value = empty
            if (!empty && !SecurityVault.isOnboardingCompleted(getApplication())) {
                // Existing user updating: mark onboarding bypassed so S1 never blocks them
                SecurityVault.setOnboardingCompleted(getApplication(), true)
            }
        }
    }

    suspend fun isDatabaseEmptyDirect(): Boolean = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(getApplication())
            db.customerDao().getCustomerCountDirect() == 0 &&
                db.transactionDao().getTransactionCountDirect() == 0 &&
                db.monthlyExpenseDao().getExpenseCountDirect() == 0
        } catch (_: Exception) {
            false
        }
    }

    fun refreshCloudBackups() {
        val appCtx = getApplication<Application>()
        if (!SecurityVault.getGoogleAccountState(appCtx).driveAuthorized) {
            _cloudBackupsList.value = emptyList()
            _cloudBackupsError.value = null
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _cloudBackupsLoading.value = true
            _cloudBackupsError.value = null
            val res = GoogleDriveCloudClient.listCloudBackups(appCtx)
            if (res.isSuccess) {
                _cloudBackupsList.value = res.getOrNull().orEmpty()
            } else {
                _cloudBackupsError.value = res.exceptionOrNull()?.message ?: "Could not load cloud backups"
            }
            _cloudBackupsLoading.value = false
        }
    }

    fun testGoogleDriveConnection(onResult: (Result<String>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = GoogleDriveCloudClient.testConnection(getApplication())
            withContext(Dispatchers.Main) { onResult(res) }
        }
    }

    fun deleteAllCloudBackups(onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = GoogleDriveCloudClient.deleteAllCloudBackups(getApplication())
            if (res.isSuccess) {
                _cloudBackupsList.value = emptyList()
            }
            withContext(Dispatchers.Main) { onResult(res) }
        }
    }

    fun encryptExistingLocalBackupsNow(onResult: (Int) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = BackupManager.encryptExistingLocalBackups(getApplication())
            refreshDailyBackupsList()
            withContext(Dispatchers.Main) { onResult(count) }
        }
    }

    fun dismissSecurityBanner() {
        SecurityVault.setSecurityBannerDismissed(getApplication(), true)
    }

    fun triggerDriveAutoBackupNow(onComplete: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val appCtx = getApplication<Application>()
                BackupManager.setPendingDriveBackup(appCtx, true)
                BackupManager.enqueueDriveBackupWork(appCtx)
                val success = BackupManager.performPendingDriveBackup(appCtx)
                refreshDailyBackupsList()
                refreshCloudBackups()
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(success)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false)
                }
            }
        }
    }

    fun triggerManualDailyBackup(onComplete: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val info = BackupManager.performDailyBackup(getApplication(), trackProgress = true)
                refreshDailyBackupsList()
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(info != null)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(false)
                }
            }
        }
    }

    fun exportBackupToUri(
        targetUri: android.net.Uri,
        encrypt: Boolean = SecurityVault.isProtectionConfigured(getApplication()),
        onComplete: (BackupManager.BackupLedgerSummary?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = BackupManager.exportBackupToUri(
                context = getApplication(),
                targetUri = targetUri,
                trackProgress = true,
                encrypt = encrypt
            )
            withContext(Dispatchers.Main) {
                onComplete(summary)
            }
        }
    }

    fun restoreBackupFromUri(
        sourceUri: android.net.Uri,
        authViewModel: AuthViewModel?,
        resumeFromCheckpoint: Boolean = false,
        onComplete: (FullBackupRestoreSummary) -> Unit
    ) {
        val sourceKey = sourceUri.toString()
        lastCancelledRestoreRetry = {
            restoreBackupFromUri(sourceUri, authViewModel, resumeFromCheckpoint = true, onComplete = onComplete)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = getApplication<Application>()
            val stagedFile = File(appCtx.cacheDir, "import_uri_${System.nanoTime()}.tmp")
            var isEncrypted = false
            try {
                appCtx.contentResolver.openInputStream(sourceUri)?.use { input ->
                    stagedFile.outputStream().use { out -> input.copyTo(out, 65536) }
                }
                if (stagedFile.exists() && stagedFile.length() > 0L) {
                    val preview = BackupManager.inspectBackupFile(stagedFile)
                    isEncrypted = preview.isEncrypted
                    if (isEncrypted) {
                        val dbEmpty = isDatabaseEmptyDirect()
                        _pendingEncryptedRestore.value = PendingEncryptedRestore(
                            stagedFile = stagedFile,
                            deleteAfterUse = true,
                            preview = preview,
                            sourceLabel = "Selected Backup File",
                            defaultReplaceExisting = dbEmpty,
                            onComplete = onComplete
                        )
                        return@launch
                    }
                }
            } catch (_: Exception) {
            }

            val result = try {
                if (stagedFile.exists() && stagedFile.length() > 0L) {
                    stagedFile.inputStream().buffered(65536).use { stream ->
                        BackupManager.importBackupFromStream(
                            context = appCtx,
                            inputStream = stream,
                            sourceKey = sourceKey,
                            resumeFromCheckpoint = resumeFromCheckpoint,
                            trackProgress = true
                        )
                    }
                } else {
                    BackupManager.StreamingRestoreResult(
                        success = false,
                        errorMessage = "Could not open backup file."
                    )
                }
            } catch (e: Exception) {
                BackupManager.StreamingRestoreResult(
                    success = false,
                    errorMessage = e.localizedMessage ?: "Restore failed"
                )
            } finally {
                if (!isEncrypted) stagedFile.delete()
            }

            if (result.success) {
                lastCancelledRestoreRetry = null
                result.profilePayload?.let { handleRestoredProfilePayload(it, authViewModel) }
                syncMonthlyExpensesToLedgerDirect()
                SecurityVault.recordVerifiedRestore(
                    appCtx,
                    SecurityVault.VerifiedRestoreSummary(
                        timestampMillis = System.currentTimeMillis(),
                        customerCount = result.customersAdded,
                        transactionCount = result.transactionsAdded,
                        expenseCount = result.expensesAdded,
                        imageCount = BackupManager.computeCurrentLedgerSummary(appCtx).imageCount,
                        sourceLabel = "Imported File"
                    )
                )
            }
            val summary = buildRestoreSummary(appCtx, result)
            withContext(Dispatchers.Main) {
                onComplete(summary)
            }
        }
    }

    fun restoreBackupFromFile(
        sourceFile: File,
        authViewModel: AuthViewModel?,
        resumeFromCheckpoint: Boolean = false,
        onComplete: (FullBackupRestoreSummary) -> Unit
    ) {
        val sourceKey = sourceFile.absolutePath
        lastCancelledRestoreRetry = {
            restoreBackupFromFile(sourceFile, authViewModel, resumeFromCheckpoint = true, onComplete = onComplete)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = getApplication<Application>()
            val preview = BackupManager.inspectBackupFile(sourceFile)
            if (preview.isEncrypted) {
                val dbEmpty = isDatabaseEmptyDirect()
                _pendingEncryptedRestore.value = PendingEncryptedRestore(
                    stagedFile = sourceFile,
                    deleteAfterUse = false,
                    preview = preview,
                    sourceLabel = sourceFile.name,
                    defaultReplaceExisting = dbEmpty,
                    onComplete = onComplete
                )
                return@launch
            }

            val result = try {
                sourceFile.inputStream().buffered(65536).use { stream ->
                    BackupManager.importBackupFromStream(
                        context = appCtx,
                        inputStream = stream,
                        sourceKey = sourceKey,
                        resumeFromCheckpoint = resumeFromCheckpoint,
                        trackProgress = true
                    )
                }
            } catch (e: Exception) {
                BackupManager.StreamingRestoreResult(
                    success = false,
                    errorMessage = e.localizedMessage ?: "Restore failed"
                )
            }

            if (result.success) {
                lastCancelledRestoreRetry = null
                result.profilePayload?.let { handleRestoredProfilePayload(it, authViewModel) }
                syncMonthlyExpensesToLedgerDirect()
            }
            val summary = buildRestoreSummary(appCtx, result)
            withContext(Dispatchers.Main) {
                onComplete(summary)
            }
        }
    }

    fun restoreEncryptedStagingFile(
        request: PendingEncryptedRestore,
        secret: String,
        unlockMode: EncryptedBackupCodec.UnlockMode,
        replaceExisting: Boolean,
        allowAccountMismatch: Boolean,
        authViewModel: AuthViewModel?,
        onOutcome: (BackupManager.AtomicRestoreOutcome) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = getApplication<Application>()
            val outcome = BackupManager.performAtomicRestoreFromFile(
                context = appCtx,
                sourceFile = request.stagedFile,
                secret = secret,
                unlockMode = unlockMode,
                replaceExistingData = replaceExisting,
                allowAccountMismatch = allowAccountMismatch,
                sourceLabel = request.sourceLabel,
                trackProgress = true,
                onApplyProfile = { payload ->
                    authViewModel?.applyRestoredProfile(
                        name = payload.name,
                        businessName = payload.businessName,
                        phone = payload.phone,
                        email = payload.email,
                        profileImagePath = java.io.File(appCtx.filesDir, "user_profile_avatar.jpg")
                            .takeIf { it.exists() && it.length() > 0L }?.absolutePath
                    )
                }
            )
            if (outcome is BackupManager.AtomicRestoreOutcome.Success) {
                syncMonthlyExpensesToLedgerDirect()
                refreshDailyBackupsList()
                dismissPendingEncryptedRestore()
            }
            withContext(Dispatchers.Main) {
                onOutcome(outcome)
            }
        }
    }

    suspend fun downloadCloudBackupToStaging(meta: DriveBackupMetadata): Result<File> = withContext(Dispatchers.IO) {
        val appCtx = getApplication<Application>()
        val dest = File(appCtx.cacheDir, "cloud_dl_${meta.fileId}_${System.nanoTime()}.tmp")
        GoogleDriveCloudClient.downloadCloudBackupToFile(appCtx, meta.fileId, dest)
    }

    suspend fun performAtomicCloudRestoreFromStagedFile(
        stagedFile: File,
        secret: String?,
        unlockMode: EncryptedBackupCodec.UnlockMode?,
        replaceExisting: Boolean,
        allowAccountMismatch: Boolean,
        sourceLabel: String,
        authViewModel: AuthViewModel?
    ): BackupManager.AtomicRestoreOutcome = withContext(Dispatchers.IO) {
        val appCtx = getApplication<Application>()
        val outcome = BackupManager.performAtomicRestoreFromFile(
            context = appCtx,
            sourceFile = stagedFile,
            secret = secret,
            unlockMode = unlockMode,
            replaceExistingData = replaceExisting,
            allowAccountMismatch = allowAccountMismatch,
            sourceLabel = sourceLabel,
            trackProgress = true,
            onApplyProfile = { payload ->
                authViewModel?.applyRestoredProfile(
                    name = payload.name,
                    businessName = payload.businessName,
                    phone = payload.phone,
                    email = payload.email,
                    profileImagePath = File(appCtx.filesDir, "user_profile_avatar.jpg")
                        .takeIf { it.exists() && it.length() > 0L }?.absolutePath
                )
            }
        )
        if (outcome is BackupManager.AtomicRestoreOutcome.Success) {
            syncMonthlyExpensesToLedgerDirect()
            refreshDailyBackupsList()
            _isDbEmptyOnStartup.value = false
        }
        outcome
    }

    private suspend fun buildRestoreSummary(
        appCtx: Application,
        result: BackupManager.StreamingRestoreResult
    ): FullBackupRestoreSummary {
        if (!result.success) {
            return FullBackupRestoreSummary(
                success = false,
                customersAdded = result.customersAdded,
                transactionsAdded = result.transactionsAdded,
                expensesAdded = result.expensesAdded,
                hasProfileInBackup = result.profilePayload != null,
                errorMessage = result.errorMessage
            )
        }
        val afterSummary = BackupManager.computeCurrentLedgerSummary(appCtx)
        return FullBackupRestoreSummary(
            success = true,
            customersAdded = result.customersAdded,
            transactionsAdded = result.transactionsAdded,
            expensesAdded = result.expensesAdded,
            hasProfileInBackup = result.profilePayload != null,
            totalCustomers = afterSummary.customerCount,
            totalTransactions = afterSummary.transactionCount,
            totalImages = afterSummary.imageCount,
            totalBalance = afterSummary.totalBalance
        )
    }

    private suspend fun handleRestoredProfilePayload(
        payload: BackupManager.StreamingProfilePayload,
        authViewModel: AuthViewModel?
    ) {
        if (authViewModel == null) return
        val context = getApplication<Application>()
        val current = authViewModel.userProfile.value
        val differs = current.name != payload.name ||
            current.businessName != payload.businessName ||
            current.phone != payload.phone ||
            current.email != payload.email ||
            (payload.profileImageBase64 != null && current.profileImageUri == null)

        if (authViewModel.hasExistingCustomProfile() && differs) {
            _pendingProfileRestore.value = PendingProfileRestore(
                name = payload.name,
                businessName = payload.businessName,
                phone = payload.phone,
                email = payload.email,
                profileImageBase64 = payload.profileImageBase64
            )
        } else {
            val savedAvatarPath = if (!payload.profileImageBase64.isNullOrBlank()) {
                com.example.utils.ImageUtils.saveProfileAvatar(context, payload.profileImageBase64)
            } else null
            authViewModel.applyRestoredProfile(
                name = payload.name,
                businessName = payload.businessName,
                phone = payload.phone,
                email = payload.email,
                profileImagePath = savedAvatarPath
            )
        }
    }

    fun refreshData() {
        viewModelScope.launch {
            _isRefreshing.value = true
            triggerManualDailyBackup()
            kotlinx.coroutines.delay(650)
            _isRefreshing.value = false
        }
    }

    // Multi-PDF Import State
    private val _showPdfConfirmDialog = MutableStateFlow(false)
    val showPdfConfirmDialog: StateFlow<Boolean> = _showPdfConfirmDialog.asStateFlow()

    private val _showPdfProgressDialog = MutableStateFlow(false)
    val showPdfProgressDialog: StateFlow<Boolean> = _showPdfProgressDialog.asStateFlow()

    private val _showPdfSummaryDialog = MutableStateFlow(false)
    val showPdfSummaryDialog: StateFlow<Boolean> = _showPdfSummaryDialog.asStateFlow()

    private val _selectedPdfUris = MutableStateFlow<List<android.net.Uri>>(emptyList())
    val selectedPdfUris: StateFlow<List<android.net.Uri>> = _selectedPdfUris.asStateFlow()

    private val _pdfProgressState = MutableStateFlow(PdfImportProgressState())
    val pdfProgressState: StateFlow<PdfImportProgressState> = _pdfProgressState.asStateFlow()

    private val _pdfSummaryResult = MutableStateFlow<MultiPdfImportSummary?>(null)
    val pdfSummaryResult: StateFlow<MultiPdfImportSummary?> = _pdfSummaryResult.asStateFlow()

    private val _showPdfPreviewDialog = MutableStateFlow(false)
    val showPdfPreviewDialog: StateFlow<Boolean> = _showPdfPreviewDialog.asStateFlow()

    private val _pdfPreviewItems = MutableStateFlow<List<PdfPreviewItem>>(emptyList())
    val pdfPreviewItems: StateFlow<List<PdfPreviewItem>> = _pdfPreviewItems.asStateFlow()

    private val _showSamplePdfExistDialog = MutableStateFlow(false)
    val showSamplePdfExistDialog: StateFlow<Boolean> = _showSamplePdfExistDialog.asStateFlow()

    fun onDownloadSamplePdfClicked(context: android.content.Context) {
        if (PdfImportEngine.checkSamplePdfsExist(context)) {
            _showSamplePdfExistDialog.value = true
        } else {
            downloadSamplePdfs(context, replace = true)
        }
    }

    fun dismissSamplePdfExistDialog() {
        _showSamplePdfExistDialog.value = false
    }

    fun downloadSamplePdfs(context: android.content.Context, replace: Boolean) {
        _showSamplePdfExistDialog.value = false
        val files = PdfImportEngine.createSamplePdfs(context, replace)
        if (files.isNotEmpty()) {
            android.widget.Toast.makeText(context, "Downloaded ${files.size} sample PDFs to Downloads folder!", android.widget.Toast.LENGTH_LONG).show()
        } else {
            android.widget.Toast.makeText(context, "Could not save sample PDFs.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun saveSampleOkCreditToUri(context: android.content.Context, uri: android.net.Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = PdfImportEngine.generateOkCreditSamplePdfBytes(context)
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(bytes)
                    os.flush()
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "OkCredit Sample PDF saved successfully!", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Error saving sample PDF: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun saveSampleReportToUri(context: android.content.Context, uri: android.net.Uri) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = PdfImportEngine.generateTransactionReportSamplePdfBytes(context)
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(bytes)
                    os.flush()
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Transaction Report Sample PDF saved successfully!", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Error saving sample PDF: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun onPdfFilesSelected(context: android.content.Context, uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        _selectedPdfUris.value = uris
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val previewItems = PdfImportEngine.generatePreviewItems(context, uris)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                _pdfPreviewItems.value = previewItems
                _showPdfPreviewDialog.value = true
            }
        }
    }

    fun onBackupFileSelected(context: android.content.Context, jsonString: String) {
        if (jsonString.isBlank()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val previewItems = parseBackupJsonToPreviewItems(context, jsonString)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                _pdfPreviewItems.value = previewItems
                _showPdfPreviewDialog.value = true
            }
        }
    }

    suspend fun parseBackupJsonToPreviewItems(context: android.content.Context, jsonString: String): List<PdfPreviewItem> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val previewItems = mutableListOf<PdfPreviewItem>()
        try {
            val rootObj = org.json.JSONObject(jsonString)
            val custArray = rootObj.optJSONArray("customers") ?: org.json.JSONArray()
            val txArray = rootObj.optJSONArray("transactions") ?: org.json.JSONArray()

            val custMap = mutableMapOf<Long, PdfPreviewItem>()

            for (i in 0 until custArray.length()) {
                val obj = custArray.getJSONObject(i)
                val oldId = obj.optLong("id", i.toLong() + 1)
                val nameVal = obj.optString("name", "Customer ${i + 1}").trim()
                val mobileVal = obj.optString("mobileNumber", "").trim()
                val addressVal = obj.optString("address", "").trim()

                val item = PdfPreviewItem(
                    uri = android.net.Uri.EMPTY,
                    fileName = "Backup: $nameVal",
                    formatType = com.example.utils.PdfFormatType.TRANSACTION_REPORT,
                    customerName = nameVal,
                    mobileNumber = mobileVal,
                    address = addressVal,
                    isSuccess = true,
                    errorMessage = if (nameVal.isBlank()) "Missing customer name" else null,
                    transactions = mutableListOf()
                )
                custMap[oldId] = item
                previewItems.add(item)
            }

            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.US)

            for (i in 0 until txArray.length()) {
                val obj = txArray.getJSONObject(i)
                val oldCustId = obj.optLong("customerId", 0L)
                val targetItem = custMap[oldCustId] ?: previewItems.firstOrNull()

                if (targetItem != null) {
                    val txType = obj.optString("transactionType", "I_PAID")
                    val txAmount = obj.optDouble("amount", 0.0)
                    val txDate = obj.optLong("dateTimestamp", System.currentTimeMillis())
                    val txComment = obj.optString("comment", "").trim()

                    val restoredAttachPath = when {
                        obj.has("attachmentBase64List") -> restoreBase64JsonArrayToLocalPaths(context, obj.getJSONArray("attachmentBase64List"), "attachments")
                        obj.has("attachmentBase64") && obj.getString("attachmentBase64").isNotBlank() -> saveBase64ToLocalFile(obj.getString("attachmentBase64"), "attachments")
                        else -> obj.optString("attachmentPath", "").ifBlank { null }
                    }

                    val previewTx = PreviewTransaction(
                        originalIndex = i,
                        dateTimestamp = txDate,
                        dateString = dateFormat.format(java.util.Date(txDate)),
                        transactionType = txType,
                        amountText = String.format(java.util.Locale.US, "%.2f", txAmount),
                        comment = txComment,
                        attachmentPath = restoredAttachPath ?: ""
                    )
                    targetItem.transactions.add(previewTx)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return@withContext previewItems
    }

    fun onPdfFilesSelected(uris: List<android.net.Uri>) {
        if (uris.isNotEmpty()) {
            _selectedPdfUris.value = uris
            _showPdfConfirmDialog.value = true
        }
    }

    fun dismissPdfPreviewDialog() {
        _showPdfPreviewDialog.value = false
        _pdfPreviewItems.value = emptyList()
        _selectedPdfUris.value = emptyList()
    }

    fun updatePreviewCustomerName(fileIndex: Int, newName: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            currentList[fileIndex].customerName = newName
            _pdfPreviewItems.value = currentList
        }
    }

    fun updatePreviewMobileNumber(fileIndex: Int, newMobile: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            currentList[fileIndex].mobileNumber = newMobile
            _pdfPreviewItems.value = currentList
        }
    }

    fun updatePreviewTransactionAmount(fileIndex: Int, txId: String, newAmountText: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            val txIndex = item.transactions.indexOfFirst { it.id == txId }
            if (txIndex != -1) {
                item.transactions[txIndex].amountText = newAmountText
                _pdfPreviewItems.value = currentList
            }
        }
    }

    fun updatePreviewTransactionType(fileIndex: Int, txId: String, newType: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            val txIndex = item.transactions.indexOfFirst { it.id == txId }
            if (txIndex != -1) {
                item.transactions[txIndex].transactionType = newType
                _pdfPreviewItems.value = currentList
            }
        }
    }

    fun deletePreviewTransaction(fileIndex: Int, txId: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            item.transactions.removeAll { it.id == txId }
            _pdfPreviewItems.value = currentList
        }
    }

    fun addPreviewTransaction(fileIndex: Int) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            val dateFormat = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.US)
            val now = System.currentTimeMillis()
            val newTx = com.example.domain.pdf.PreviewTransaction(
                id = java.util.UUID.randomUUID().toString(),
                originalIndex = item.transactions.size,
                dateTimestamp = now,
                dateString = dateFormat.format(java.util.Date(now)),
                transactionType = "I_PAID",
                amountText = "0.00",
                comment = "Manual Entry"
            )
            item.transactions.add(0, newTx)
            _pdfPreviewItems.value = currentList
        }
    }

    fun updatePreviewTransactionComment(fileIndex: Int, txId: String, newComment: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            val txIndex = item.transactions.indexOfFirst { it.id == txId }
            if (txIndex != -1) {
                item.transactions[txIndex].comment = newComment
                _pdfPreviewItems.value = currentList
            }
        }
    }

    fun updatePreviewTransactionDate(fileIndex: Int, txId: String, newDateString: String) {
        val currentList = _pdfPreviewItems.value.map { item ->
            val txList = item.transactions.map { it.copy() }.toMutableList()
            item.copy(transactions = txList)
        }.toMutableList()
        if (fileIndex in currentList.indices) {
            val item = currentList[fileIndex]
            val txIndex = item.transactions.indexOfFirst { it.id == txId }
            if (txIndex != -1) {
                item.transactions[txIndex].dateString = newDateString
                _pdfPreviewItems.value = currentList
            }
        }
    }

    fun confirmAndImportPdfPreview(context: android.content.Context) {
        val items = _pdfPreviewItems.value
        if (items.isEmpty()) return

        _showPdfPreviewDialog.value = false
        _showPdfProgressDialog.value = true

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val summary = PdfImportEngine.commitPreviewItems(
                context = context,
                items = items,
                repository = repository,
                onProgress = { currentIdx, total, customerName ->
                    _pdfProgressState.value = PdfImportProgressState(currentIdx, total, customerName)
                }
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                _pdfSummaryResult.value = summary
                _showPdfProgressDialog.value = false
                _showPdfSummaryDialog.value = true
                _pdfPreviewItems.value = emptyList()
                _selectedPdfUris.value = emptyList()
            }
        }
    }

    fun dismissPdfConfirmDialog() {
        _showPdfConfirmDialog.value = false
        _selectedPdfUris.value = emptyList()
    }

    fun startMultiPdfImport(context: android.content.Context) {
        val uris = _selectedPdfUris.value
        if (uris.isEmpty()) return

        _showPdfConfirmDialog.value = false
        _showPdfProgressDialog.value = true

        viewModelScope.launch {
            val summary = PdfImportEngine.processMultiplePdfs(
                context = context,
                pdfUris = uris,
                repository = repository,
                onProgress = { currentIdx, total, customerName ->
                    _pdfProgressState.value = PdfImportProgressState(currentIdx, total, customerName)
                }
            )
            _pdfSummaryResult.value = summary
            _showPdfProgressDialog.value = false
            _showPdfSummaryDialog.value = true
            _selectedPdfUris.value = emptyList()
        }
    }

    fun dismissPdfSummaryDialog() {
        _showPdfSummaryDialog.value = false
        _pdfSummaryResult.value = null
    }

    init {
        val database = AppDatabase.getDatabase(application)
        repository = DailyExpenseRepository(database, application)

        // Defer disk & status warmups off main thread so cold start / first frame renders cleanly
        viewModelScope.launch(Dispatchers.IO) {
            BackupManager.refreshBackupStatus(getApplication())
            kotlinx.coroutines.delay(1500)
            try {
                val activePaths = repository.getAllActiveImagePaths()
                com.example.utils.ImageUtils.cleanOrphanedImages(getApplication(), activePaths)
                com.example.utils.ImageUtils.cleanupTempCacheFiles(getApplication())
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // Automated Daily Backup Check (Streaming O(1) disk backup) + DB Empty Detection
        viewModelScope.launch(Dispatchers.IO) {
            val empty = isDatabaseEmptyDirect()
            _isDbEmptyOnStartup.value = empty
            if (!empty && !SecurityVault.isOnboardingCompleted(getApplication())) {
                SecurityVault.setOnboardingCompleted(getApplication(), true)
            }
            kotlinx.coroutines.delay(2500)
            val list = BackupManager.getDailyBackups(getApplication())
            _dailyBackupsList.value = list
            if (BackupManager.isBackupNeededToday(getApplication())) {
                BackupManager.performDailyBackup(getApplication(), trackProgress = false)
                _dailyBackupsList.value = BackupManager.getDailyBackups(getApplication())
            }
        }

        // Real-time automatic syncing of monthly expenses into ledger via grouped SQL totals
        viewModelScope.launch(Dispatchers.IO) {
            repository.observeGroupedMonthTotals()
                .distinctUntilChanged()
                .collect {
                    syncMonthlyExpensesToLedgerDirect()
                }
        }
    }

    val allCategories: StateFlow<List<CategoryEntity>> = repository.allCategories.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val pendingSyncCount: StateFlow<Int> = combine(
        repository.observeUnsyncedEntriesCount(),
        com.example.utils.BackupManager.pendingOfflineMutationsFlow,
        hasPendingDriveBackup
    ) { unsyncedDb, offlineMutations, pendingDrive ->
        val total = unsyncedDb + offlineMutations
        if (total == 0 && pendingDrive) 1 else total
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = com.example.utils.BackupManager.getPendingOfflineMutationsCount(application) +
            (if (com.example.utils.BackupManager.hasPendingDriveBackup(application)) 1 else 0)
    )

    val showDashboardBackupAlert: StateFlow<Boolean> = combine(
        driveFolderName,
        SecurityVault.googleAccountFlow,
        pendingSyncCount,
        backupStatus
    ) { driveFolder, googleAcct, pendingCount, status ->
        val driveConnected = driveFolder != null || (googleAcct.signedIn && googleAcct.driveAuthorized)
        com.example.utils.BackupManager.shouldShowBackupAlert(
            driveConnected = driveConnected,
            pendingCount = pendingCount,
            backupTaken = status.lastBackupTimestamp > 0L,
            backupState = status.state
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = com.example.utils.BackupManager.shouldShowBackupAlert(
            driveConnected = com.example.utils.BackupManager.isDriveConnected(application),
            pendingCount = com.example.utils.BackupManager.getPendingOfflineMutationsCount(application) +
                (if (com.example.utils.BackupManager.hasPendingDriveBackup(application)) 1 else 0),
            backupTaken = com.example.utils.BackupManager.getLastDriveBackupTime(application) > 0L,
            backupState = com.example.utils.BackupManager.backupStatusFlow.value.state
        )
    )

    // 1. Independent Customer List Search State (Customer List page only)
    private val _customerSearchQuery = MutableStateFlow("")
    val customerSearchQuery: StateFlow<String> = _customerSearchQuery.asStateFlow()

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private val debouncedCustomerSearch = _customerSearchQuery.debounce { q ->
        if (q.isBlank()) 0L else 250L
    }

    // 1b. Main Dashboard Global Search State (customers, credit/debit transactions, expenses)
    private val _dashboardSearchQuery = MutableStateFlow("")
    val dashboardSearchQuery: StateFlow<String> = _dashboardSearchQuery.asStateFlow()

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private val debouncedDashboardSearch = _dashboardSearchQuery.debounce { q ->
        if (q.isBlank()) 0L else 120L
    }

    // 2. Independent Transaction Search State (Customer Details page only)
    private val _activeCustomerDetailId = MutableStateFlow<Long?>(null)
    private val _transactionSearchQuery = MutableStateFlow("")
    val transactionSearchQuery: StateFlow<String> = _transactionSearchQuery.asStateFlow()

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private val debouncedTxSearch = _transactionSearchQuery.debounce { q ->
        if (q.isBlank()) 0L else 250L
    }

    private val _selectedFilter = MutableStateFlow(CustomerFilter.ALL)
    val selectedFilter: StateFlow<CustomerFilter> = _selectedFilter.asStateFlow()

    private val _recentEntryTypeFilter = MutableStateFlow<String?>(null)
    private val _pickerSearchQuery = MutableStateFlow("")
    private val _selectedExpenseMonthYear = MutableStateFlow(LedgerDateFormatter.formatCurrentMonthYearKey())

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private val debouncedPickerSearch = _pickerSearchQuery.debounce { q ->
        if (q.isBlank()) 0L else 250L
    }

    // Legacy flows preserved lazily (WhileSubscribed) for backward compatibility & existing tests
    val customersWithTransactions: StateFlow<List<CustomerWithTransactions>> =
        repository.customersWithTransactions.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val customerSummaries: StateFlow<List<CustomerBalanceSummary>> = customersWithTransactions
        .map { list ->
            list.map { cwt ->
                val paid = cwt.transactions.filter { it.transactionType == "I_PAID" }.sumOf { it.amount }
                val received = cwt.transactions.filter { it.transactionType == "I_RECEIVED" }.sumOf { it.amount }
                val lastTx = cwt.transactions.maxOfOrNull { it.dateTimestamp }
                CustomerBalanceSummary(
                    customer = cwt.customer,
                    totalPaid = paid,
                    totalReceived = received,
                    netBalance = paid - received,
                    lastTransactionDate = lastTx,
                    transactionComments = cwt.transactions.map { it.comment },
                    transactionAmounts = cwt.transactions.map { it.amount }
                )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val filteredCustomerSummaries: StateFlow<List<CustomerBalanceSummary>> = combine(
        customerSummaries,
        debouncedCustomerSearch,
        _selectedFilter
    ) { summaries, query, filter ->
        val cleanQuery = query.trim()
        summaries.filter { summary ->
            val matchesQuery = cleanQuery.isBlank() ||
                    summary.customer.name.contains(cleanQuery, ignoreCase = true) ||
                    summary.customer.mobileNumber.contains(cleanQuery, ignoreCase = true) ||
                    summary.customer.address.contains(cleanQuery, ignoreCase = true) ||
                    summary.customer.email.contains(cleanQuery, ignoreCase = true) ||
                    summary.customer.notes.contains(cleanQuery, ignoreCase = true)

            val matchesFilter = when (filter) {
                CustomerFilter.ALL -> true
                CustomerFilter.YOU_GET -> summary.netBalance > 0.01
                CustomerFilter.YOU_GIVE -> summary.netBalance < -0.01
                CustomerFilter.COLLECT_TODAY -> summary.customer.collectToday
                CustomerFilter.SETTLED -> Math.abs(summary.netBalance) <= 0.01
            }

            matchesQuery && matchesFilter
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Scalable SQL-backed flows & Paging 3 streams (50,000+ customers / 900,000+ transactions)
    val dashboardSummary: StateFlow<DashboardSummary> = repository.observeDashboardSummaryTuple()
        .map { tuple ->
            DashboardSummary(
                totalYouWillReceive = tuple.totalYouWillReceive,
                totalYouNeedToPay = tuple.totalYouNeedToPay,
                totalExpenses = tuple.totalExpenses,
                totalBalance = tuple.totalYouWillReceive - tuple.totalYouNeedToPay,
                totalCustomersCount = tuple.totalCustomersCount
            )
        }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = DashboardSummary()
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val customerSummariesPagedFlow: Flow<PagingData<CustomerBalanceSummary>> = combine(
        debouncedCustomerSearch,
        _selectedFilter
    ) { query, filter ->
        query to filter
    }.flatMapLatest { (query, filter) ->
        Pager(
            config = PagingConfig(
                pageSize = 30,
                prefetchDistance = 12,
                initialLoadSize = 40,
                enablePlaceholders = false
            )
        ) {
            repository.getCustomerSummariesPaged(filter, query)
        }.flow.map { pagingData ->
            pagingData.map { it.toCustomerBalanceSummary() }
        }
    }.cachedIn(viewModelScope)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val pickerCustomersPagedFlow: Flow<PagingData<CustomerEntity>> = debouncedPickerSearch
        .flatMapLatest { query ->
            Pager(
                config = PagingConfig(
                    pageSize = 30,
                    prefetchDistance = 10,
                    enablePlaceholders = false
                )
            ) {
                repository.getCustomersPagedForPicker(query)
            }.flow
        }.cachedIn(viewModelScope)

    fun setPickerSearchQuery(query: String) {
        _pickerSearchQuery.value = query
    }

    val dueCustomersFlow: StateFlow<List<CustomerBalanceSummary>> = repository.observeDueCustomers()
        .map { rows -> rows.map { it.toCustomerBalanceSummary() } }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val allTransactions: StateFlow<List<TransactionEntity>> = repository.allTransactions.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val recentTransactions: StateFlow<List<RecentTransactionEntry>> = _recentEntryTypeFilter
        .flatMapLatest { filterType ->
            repository.observeRecentTransactionsWithCustomer(filterType, limit = 30)
        }
        .map { tuples ->
            tuples.map { tuple ->
                RecentTransactionEntry(
                    transaction = tuple.toTransactionEntity(),
                    customer = tuple.toCustomerEntity()
                )
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun setRecentEntryTypeFilter(filterType: String?) {
        _recentEntryTypeFilter.value = filterType
    }

    val allExpenses: StateFlow<List<MonthlyExpenseEntity>> = repository.allExpenses.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val dashboardGlobalSearchResults: StateFlow<com.example.utils.DashboardGlobalSearchResults> =
        debouncedDashboardSearch
            .mapLatest { rawQuery ->
                val clean = rawQuery.trim()
                if (clean.isBlank()) {
                    com.example.utils.DashboardGlobalSearchResults(query = "")
                } else {
                    val lower = clean.lowercase(Locale.getDefault())
                    val numeric = lower.replace("₹", "").replace(",", "").replace(" ", "").trim()
                    val hasDigits = numeric.any { it.isDigit() }
                    val dayRange = LedgerDateFormatter.parseSearchDateToDayRange(clean)

                    val customerRows = repository.searchCustomersForDashboardDirect(clean, limit = 25)
                    val txRows = repository.searchTransactionsForDashboardDirect(
                        query = clean,
                        numericQuery = numeric,
                        hasDigits = hasDigits,
                        dayRange = dayRange,
                        limit = 25
                    )
                    val expenseRows = repository.searchExpensesForDashboardDirect(
                        query = clean,
                        numericQuery = numeric,
                        hasDigits = hasDigits,
                        dayRange = dayRange,
                        limit = 25
                    )

                    com.example.utils.DashboardGlobalSearchResults(
                        query = clean,
                        customers = customerRows.map { it.toCustomerBalanceSummary() },
                        transactions = txRows.map {
                            RecentTransactionEntry(
                                transaction = it.toTransactionEntity(),
                                customer = it.toCustomerEntity()
                            )
                        },
                        expenses = expenseRows
                    )
                }
            }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = com.example.utils.DashboardGlobalSearchResults()
            )

    fun setDashboardSearchQuery(query: String) {
        _dashboardSearchQuery.value = query
    }

    fun clearDashboardSearchQuery() {
        _dashboardSearchQuery.value = ""
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val customerDetailTotalsFlow: StateFlow<CustomerDetailTotalsTuple> = _activeCustomerDetailId
        .flatMapLatest { custId ->
            if (custId != null) repository.observeCustomerDetailTotals(custId)
            else flowOf(CustomerDetailTotalsTuple(0.0, 0.0, 0))
        }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = CustomerDetailTotalsTuple(0.0, 0.0, 0)
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val customerGalleryCountFlow: StateFlow<Int> = _activeCustomerDetailId
        .flatMapLatest { custId ->
            if (custId != null) repository.observeGalleryCountForCustomer(custId)
            else flowOf(0)
        }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val customerDetailTransactionsPagedFlow: Flow<PagingData<TransactionWithRunningTotalTuple>> = combine(
        _activeCustomerDetailId,
        debouncedTxSearch
    ) { custId, query ->
        custId to query
    }.flatMapLatest { (custId, query) ->
        if (custId == null) {
            flowOf(PagingData.empty())
        } else {
            val dayRange = if (query.isNotBlank()) LedgerDateFormatter.parseSearchDateToDayRange(query) else null
            Pager(
                config = PagingConfig(
                    pageSize = 30,
                    prefetchDistance = 12,
                    initialLoadSize = 40,
                    enablePlaceholders = false
                )
            ) {
                repository.getCustomerTransactionsPagedWithTotals(custId, query, dayRange)
            }.flow
        }
    }.cachedIn(viewModelScope)

    fun getCustomerGalleryPagedFlow(customerId: Long): Flow<PagingData<CustomerGalleryItem>> {
        return Pager(
            config = PagingConfig(
                pageSize = 24,
                prefetchDistance = 8,
                enablePlaceholders = false
            )
        ) {
            repository.getCustomerGalleryTransactionsPaged(customerId)
        }.flow.map { pagingData ->
            pagingData.flatMap { tx ->
                tx.attachmentPath
                    .orEmpty()
                    .split('|')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .mapIndexed { idx, path ->
                        CustomerGalleryItem(
                            id = "${tx.id}_${idx}_${path.hashCode()}",
                            transaction = tx,
                            imagePath = path,
                            indexInTransaction = idx
                        )
                    }
            }
        }.cachedIn(viewModelScope)
    }

    fun setMonthlyExpenseMonth(monthYear: String) {
        if (monthYear.isNotBlank()) {
            _selectedExpenseMonthYear.value = monthYear
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val monthlyExpensesPagedFlow: Flow<PagingData<MonthlyExpenseEntity>> = _selectedExpenseMonthYear
        .flatMapLatest { monthYear ->
            Pager(
                config = PagingConfig(
                    pageSize = 30,
                    prefetchDistance = 10,
                    enablePlaceholders = false
                )
            ) {
                repository.getMonthlyExpensesPaged(monthYear)
            }.flow
        }.cachedIn(viewModelScope)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val monthlyExpenseTotalsFlow: StateFlow<MonthTotalCountTuple> = _selectedExpenseMonthYear
        .flatMapLatest { monthYear ->
            repository.observeMonthTotalAndCount(monthYear)
        }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = MonthTotalCountTuple(0.0, 0)
        )

    fun observeMonthExpenseTotalAndCount(monthYear: String): Flow<MonthTotalCountTuple> =
        repository.observeMonthTotalAndCount(monthYear)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val filteredCustomerTransactions: StateFlow<List<TransactionEntity>> = combine(
        _activeCustomerDetailId.flatMapLatest { custId ->
            if (custId != null) repository.getTransactionsForCustomer(custId) else flowOf(emptyList())
        },
        debouncedTxSearch
    ) { txList, query ->
        val clean = query.trim().lowercase()
        if (clean.isBlank()) {
            txList
        } else {
            txList.filter { tx ->
                val commentMatches = tx.comment.lowercase().contains(clean)
                val categoryMatches = tx.category.lowercase().contains(clean)
                val modeMatches = tx.paymentMode.lowercase().contains(clean)
                val statusMatches = tx.status.lowercase().contains(clean)
                val typeMatches = if (clean == "paid" || clean == "gave") tx.transactionType == "I_PAID"
                                  else if (clean == "received" || clean == "got") tx.transactionType == "I_RECEIVED"
                                  else false
                val amountMatches = tx.amount.toString().contains(clean) ||
                        String.format(Locale.US, "%.2f", tx.amount).contains(clean) ||
                        String.format(Locale.US, "%.0f", tx.amount).contains(clean)
                val dateStr = LedgerDateFormatter.formatDateTimeWithYear(tx.dateTimestamp).lowercase()
                val dateMatches = dateStr.contains(clean)

                commentMatches || categoryMatches || modeMatches || statusMatches || amountMatches || dateMatches || typeMatches
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    fun setCustomerSearchQuery(query: String) {
        _customerSearchQuery.value = query
    }

    fun clearCustomerSearchQuery() {
        _customerSearchQuery.value = ""
    }

    fun setTransactionSearchQuery(query: String) {
        _transactionSearchQuery.value = query
    }

    fun clearTransactionSearchQuery() {
        _transactionSearchQuery.value = ""
    }

    fun setActiveCustomerDetailId(customerId: Long?) {
        _activeCustomerDetailId.value = customerId
        _transactionSearchQuery.value = ""
    }

    fun getTransactionsForCustomerPagedFlow(customerId: Long): Flow<PagingData<TransactionEntity>> {
        return Pager(
            config = PagingConfig(pageSize = 30, enablePlaceholders = false)
        ) {
            repository.getTransactionsForCustomerPaged(customerId)
        }.flow.cachedIn(viewModelScope)
    }

    fun setFilter(filter: CustomerFilter) {
        _selectedFilter.value = filter
    }

    fun getTransactionsForCustomer(customerId: Long): Flow<List<TransactionEntity>> {
        return repository.getTransactionsForCustomer(customerId)
    }

    fun getCustomerFlow(customerId: Long): Flow<CustomerEntity?> {
        return repository.getCustomerById(customerId)
    }

    private fun CustomerSummaryRowTuple.toCustomerBalanceSummary(): CustomerBalanceSummary =
        CustomerBalanceSummary(
            customer = CustomerEntity(
                id = id,
                name = name,
                mobileNumber = mobileNumber,
                address = address,
                email = email,
                notes = notes,
                profilePhotoUri = profilePhotoUri,
                collectToday = collectToday,
                collectDueDate = collectDueDate,
                createdTimestamp = createdTimestamp,
                lastUpdatedTimestamp = lastUpdatedTimestamp,
                reminderEnabled = reminderEnabled
            ),
            totalPaid = totalPaid,
            totalReceived = totalReceived,
            netBalance = totalPaid - totalReceived,
            lastTransactionDate = lastTransactionDate
        )

    // ---- Summary Tab (SQLite half-open boundaries + Graph + Paging 3 Entries) ----
    private val _summaryTopTab = MutableStateFlow(0)
    private val _summaryGranularity = MutableStateFlow(SummaryGranularity.MONTHLY)
    private val _summaryAnchor = MutableStateFlow(SummaryAnchor.today())
    private val _summarySelectedBucketKey = MutableStateFlow<String?>(null)
    private val _summaryDrillDownKey = MutableStateFlow<String?>(null)

    fun setSummaryTopTab(tab: Int) {
        _summaryTopTab.value = tab.coerceIn(0, 3)
        when (tab) {
            1 -> setSummaryGranularity(SummaryGranularity.DAILY)
            2 -> setSummaryGranularity(SummaryGranularity.MONTHLY)
            3 -> setSummaryGranularity(SummaryGranularity.YEARLY)
        }
    }

    fun setSummaryGranularity(granularity: SummaryGranularity) {
        _summaryGranularity.value = granularity
        _summarySelectedBucketKey.value = null
        _summaryDrillDownKey.value = null
    }

    fun setSummaryAnchor(anchor: SummaryAnchor) {
        _summaryAnchor.value = SummaryPeriodHelper.clampToToday(anchor)
        _summarySelectedBucketKey.value = null
        _summaryDrillDownKey.value = null
    }

    fun stepSummaryPeriod(delta: Int) {
        val current = _summaryAnchor.value
        val next = SummaryPeriodHelper.stepAnchor(_summaryGranularity.value, current, delta)
        _summaryAnchor.value = next
        _summarySelectedBucketKey.value = null
        _summaryDrillDownKey.value = null
    }

    fun resetSummaryToCurrent() {
        _summaryAnchor.value = SummaryAnchor.today()
        _summarySelectedBucketKey.value = null
        _summaryDrillDownKey.value = null
    }

    fun selectSummaryChartBucket(bucketKey: String?) {
        _summarySelectedBucketKey.value = if (_summarySelectedBucketKey.value == bucketKey) null else bucketKey
    }

    fun openChartBucketEntries(bucketKey: String) {
        val range = SummaryPeriodHelper.parseBucketKeyToRange(bucketKey)
        if (range != null) {
            _summaryDrillDownKey.value = bucketKey
        }
    }

    fun clearChartDrillDown() {
        _summaryDrillDownKey.value = null
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val summaryTopOverviewState: StateFlow<SummaryTopOverviewState> = combine(
        _summaryTopTab,
        _summaryAnchor
    ) { tab, anchor ->
        tab to anchor
    }.flatMapLatest { (tab, anchor) ->
        val effectiveAnchor = if (tab == 0) SummaryAnchor.today() else anchor
        val dayRange = SummaryPeriodHelper.dayRange(effectiveAnchor.year, effectiveAnchor.monthZeroBased, effectiveAnchor.dayOfMonth)
        val monthRange = SummaryPeriodHelper.monthRange(effectiveAnchor.year, effectiveAnchor.monthZeroBased)
        val yearRange = SummaryPeriodHelper.yearRange(effectiveAnchor.year)
        combine(
            repository.observeSummaryPeriodTotals(dayRange.startMillis, dayRange.endMillis),
            repository.observeSummaryPeriodTotals(monthRange.startMillis, monthRange.endMillis),
            repository.observeSummaryPeriodTotals(yearRange.startMillis, yearRange.endMillis)
        ) { d, m, y ->
            SummaryTopOverviewState(
                selectedTab = tab,
                anchor = anchor,
                dailyTotals = d,
                monthlyTotals = m,
                yearlyTotals = y
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SummaryTopOverviewState()
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val summaryChartState: StateFlow<SummaryChartUiState> = combine(
        _summaryGranularity,
        _summaryAnchor,
        _summarySelectedBucketKey,
        _summaryDrillDownKey
    ) { granularity, anchor, selectedKey, drillKey ->
        Quad(granularity, anchor, selectedKey, drillKey)
    }.flatMapLatest { (granularity, anchor, selectedKey, drillKey) ->
        val overviewRange = SummaryPeriodHelper.periodRange(granularity, anchor)
        val chartRange = SummaryPeriodHelper.chartRange(granularity, anchor)
        val bucketsFlow = when (granularity) {
            SummaryGranularity.DAILY -> repository.observeDailyBuckets(chartRange.startMillis, chartRange.endMillis)
            SummaryGranularity.MONTHLY -> repository.observeMonthlyBuckets(chartRange.startMillis, chartRange.endMillis)
            SummaryGranularity.YEARLY -> repository.observeYearlyBuckets(chartRange.startMillis, chartRange.endMillis)
        }
        combine(
            repository.observeSummaryPeriodTotals(overviewRange.startMillis, overviewRange.endMillis),
            bucketsFlow
        ) { overviewTotals, rawBuckets ->
            buildSummaryChartUiState(
                granularity = granularity,
                anchor = anchor,
                selectedBucketKey = selectedKey,
                drillDownBucketKey = drillKey,
                overviewTotals = overviewTotals,
                rawBuckets = rawBuckets
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SummaryChartUiState(
            isLoading = true,
            periodLabel = SummaryPeriodHelper.formatPeriodLabel(SummaryGranularity.MONTHLY, SummaryAnchor.today())
        )
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val summaryGroupSubtotalsMap: StateFlow<Map<String, SummaryChartBucketTuple>> = combine(
        _summaryGranularity,
        _summaryAnchor,
        _summaryDrillDownKey
    ) { granularity, anchor, drillKey ->
        Triple(granularity, anchor, drillKey)
    }.flatMapLatest { (granularity, anchor, drillKey) ->
        val range = drillKey?.let { SummaryPeriodHelper.parseBucketKeyToRange(it) }
            ?: SummaryPeriodHelper.periodRange(granularity, anchor)
        val effectiveGranularity = when {
            drillKey == null -> granularity
            drillKey.count { it == '-' } == 2 -> SummaryGranularity.DAILY
            drillKey.count { it == '-' } == 1 -> SummaryGranularity.MONTHLY
            else -> SummaryGranularity.YEARLY
        }
        when (effectiveGranularity) {
            SummaryGranularity.DAILY -> flowOf(emptyMap())
            SummaryGranularity.MONTHLY -> repository.observeDailyBuckets(range.startMillis, range.endMillis)
                .map { list -> list.associateBy { it.bucketKey } }
            SummaryGranularity.YEARLY -> repository.observeMonthlyBuckets(range.startMillis, range.endMillis)
                .map { list -> list.associateBy { it.bucketKey } }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyMap()
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val summaryEntriesPagedFlow: Flow<PagingData<SummaryEntryListItem>> = combine(
        _summaryGranularity,
        _summaryAnchor,
        _summaryDrillDownKey
    ) { granularity, anchor, drillKey ->
        Triple(granularity, anchor, drillKey)
    }.flatMapLatest { (granularity, anchor, drillKey) ->
        val range = drillKey?.let { SummaryPeriodHelper.parseBucketKeyToRange(it) }
            ?: SummaryPeriodHelper.periodRange(granularity, anchor)
        val effectiveGranularity = when {
            drillKey == null -> granularity
            drillKey.count { it == '-' } == 2 -> SummaryGranularity.DAILY
            drillKey.count { it == '-' } == 1 -> SummaryGranularity.MONTHLY
            else -> SummaryGranularity.YEARLY
        }
        Pager(
            config = PagingConfig(pageSize = 30, enablePlaceholders = false)
        ) {
            repository.getSummaryTransactionsPaged(range.startMillis, range.endMillis)
        }.flow.map { pagingData ->
            val rows = pagingData.map { tuple -> SummaryEntryListItem.EntryRow(tuple) }
            when (effectiveGranularity) {
                SummaryGranularity.DAILY -> rows.map { it as SummaryEntryListItem }
                SummaryGranularity.MONTHLY -> rows.insertSeparators { before: SummaryEntryListItem.EntryRow?, after: SummaryEntryListItem.EntryRow? ->
                    if (after == null) return@insertSeparators null
                    val afterDay = SummaryPeriodHelper.localDayKeyFromMillis(after.tuple.dateTimestamp)
                    val beforeDay = before?.let { SummaryPeriodHelper.localDayKeyFromMillis(it.tuple.dateTimestamp) }
                    if (beforeDay != afterDay) {
                        SummaryEntryListItem.GroupHeader(
                            groupKey = afterDay,
                            title = SummaryPeriodHelper.formatDayHeaderLabel(afterDay),
                            granularity = SummaryGranularity.MONTHLY
                        )
                    } else null
                }
                SummaryGranularity.YEARLY -> rows.insertSeparators { before: SummaryEntryListItem.EntryRow?, after: SummaryEntryListItem.EntryRow? ->
                    if (after == null) return@insertSeparators null
                    val afterMonth = SummaryPeriodHelper.localMonthKeyFromMillis(after.tuple.dateTimestamp)
                    val beforeMonth = before?.let { SummaryPeriodHelper.localMonthKeyFromMillis(it.tuple.dateTimestamp) }
                    if (beforeMonth != afterMonth) {
                        SummaryEntryListItem.GroupHeader(
                            groupKey = afterMonth,
                            title = SummaryPeriodHelper.formatMonthHeaderLabel(afterMonth),
                            granularity = SummaryGranularity.YEARLY
                        )
                    } else null
                }
            }
        }
    }.cachedIn(viewModelScope)

    private fun buildSummaryChartUiState(
        granularity: SummaryGranularity,
        anchor: SummaryAnchor,
        selectedBucketKey: String?,
        drillDownBucketKey: String?,
        overviewTotals: SummaryPeriodTotalsTuple,
        rawBuckets: List<SummaryChartBucketTuple>
    ): SummaryChartUiState {
        val bucketByKey = rawBuckets.associateBy { it.bucketKey }
        val today = SummaryAnchor.today()
        val monthShortNames = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        val basePoints: List<SummaryChartPoint> = when (granularity) {
            SummaryGranularity.DAILY -> {
                val daysCount = SummaryPeriodHelper.daysInMonth(anchor.year, anchor.monthZeroBased)
                val selectedDayKey = SummaryPeriodHelper.dayBucketKey(anchor.year, anchor.monthZeroBased, anchor.dayOfMonth)
                var runningCum = 0.0
                (1..daysCount).map { day ->
                    val key = SummaryPeriodHelper.dayBucketKey(anchor.year, anchor.monthZeroBased, day)
                    val b = bucketByKey[key]
                    val paid = b?.totalPaid ?: 0.0
                    val rec = b?.totalReceived ?: 0.0
                    val net = rec - paid
                    runningCum += net
                    SummaryChartPoint(
                        bucketKey = key,
                        xLabel = day.toString(),
                        fullLabel = SummaryPeriodHelper.formatDayHeaderLabel(key),
                        totalPaid = paid,
                        totalReceived = rec,
                        netChange = net,
                        cumulativeBalance = runningCum,
                        entryCount = b?.entryCount ?: 0,
                        isCurrentOrSelected = (key == selectedDayKey)
                    )
                }
            }
            SummaryGranularity.MONTHLY -> {
                val activeMonthKey = SummaryPeriodHelper.monthBucketKey(anchor.year, anchor.monthZeroBased)
                var runningCum = 0.0
                (0..11).map { m ->
                    val key = SummaryPeriodHelper.monthBucketKey(anchor.year, m)
                    val b = bucketByKey[key]
                    val paid = b?.totalPaid ?: 0.0
                    val rec = b?.totalReceived ?: 0.0
                    val net = rec - paid
                    runningCum += net
                    SummaryChartPoint(
                        bucketKey = key,
                        xLabel = monthShortNames[m],
                        fullLabel = "${monthShortNames[m]} ${anchor.year}",
                        totalPaid = paid,
                        totalReceived = rec,
                        netChange = net,
                        cumulativeBalance = runningCum,
                        entryCount = b?.entryCount ?: 0,
                        isCurrentOrSelected = (key == activeMonthKey)
                    )
                }
            }
            SummaryGranularity.YEARLY -> {
                val activeYearKey = anchor.year.toString()
                val sorted = if (rawBuckets.isEmpty()) {
                    emptyList()
                } else {
                    rawBuckets.sortedBy { it.bucketKey }
                }
                var runningCum = 0.0
                sorted.map { b ->
                    val net = b.totalReceived - b.totalPaid
                    runningCum += net
                    SummaryChartPoint(
                        bucketKey = b.bucketKey,
                        xLabel = b.bucketKey,
                        fullLabel = b.bucketKey,
                        totalPaid = b.totalPaid,
                        totalReceived = b.totalReceived,
                        netChange = net,
                        cumulativeBalance = runningCum,
                        entryCount = b.entryCount,
                        isCurrentOrSelected = (b.bucketKey == activeYearKey)
                    )
                }
            }
        }

        val activePointsWithVolume = basePoints.filter { it.entryCount > 0 || it.totalPaid > 0.0 || it.totalReceived > 0.0 }
        val highestPoint = activePointsWithVolume.maxByOrNull { it.totalPaid + it.totalReceived }
        val lowestPoint = activePointsWithVolume.minByOrNull { it.totalPaid + it.totalReceived }

        val decoratedPoints = basePoints.map { pt ->
            pt.copy(
                isHighest = highestPoint != null && pt.bucketKey == highestPoint.bucketKey,
                isLowest = lowestPoint != null && pt.bucketKey == lowestPoint.bucketKey && highestPoint?.bucketKey != lowestPoint.bucketKey
            )
        }

        val drillDownLabel = drillDownBucketKey?.let { key ->
            when (key.count { it == '-' }) {
                2 -> SummaryPeriodHelper.formatDayHeaderLabel(key)
                1 -> SummaryPeriodHelper.formatMonthHeaderLabel(key)
                else -> key
            }
        }

        return SummaryChartUiState(
            isLoading = false,
            granularity = granularity,
            anchor = anchor,
            periodLabel = SummaryPeriodHelper.formatPeriodLabel(granularity, anchor),
            canStepForward = SummaryPeriodHelper.canStepForward(granularity, anchor, today),
            overview = SummaryPeriodOverview(
                totalPaid = overviewTotals.totalPaid,
                totalReceived = overviewTotals.totalReceived,
                netBalance = overviewTotals.totalReceived - overviewTotals.totalPaid,
                entryCount = overviewTotals.entryCount,
                customerCount = overviewTotals.customerCount,
                highestLabel = highestPoint?.fullLabel,
                highestAmount = highestPoint?.let { it.totalPaid + it.totalReceived } ?: 0.0
            ),
            points = decoratedPoints,
            selectedBucketKey = selectedBucketKey ?: decoratedPoints.firstOrNull { it.isCurrentOrSelected && it.entryCount > 0 }?.bucketKey,
            drillDownBucketKey = drillDownBucketKey,
            drillDownLabel = drillDownLabel
        )
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    // Customer Actions
    fun addCustomer(
        name: String,
        mobileNumber: String,
        address: String = "",
        email: String = "",
        notes: String = "",
        collectToday: Boolean = false,
        collectDueDate: Long? = null,
        reminderEnabled: Boolean = true,
        profilePhotoUri: String? = null,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.insertCustomer(
                        CustomerEntity(
                            name = name.trim(),
                            mobileNumber = mobileNumber.trim(),
                            address = address.trim(),
                            email = email.trim(),
                            notes = notes.trim(),
                            collectToday = collectToday,
                            collectDueDate = collectDueDate,
                            reminderEnabled = reminderEnabled,
                            profilePhotoUri = profilePhotoUri,
                            createdTimestamp = System.currentTimeMillis(),
                            lastUpdatedTimestamp = System.currentTimeMillis()
                        )
                    )
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun updateCustomer(
        customer: CustomerEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.updateCustomer(customer.copy(lastUpdatedTimestamp = System.currentTimeMillis()))
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun updateCustomerReminderEnabled(customerId: Long, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateCustomerReminderEnabled(customerId, enabled)
        }
    }

    fun sendDueSmsRemindersNow(onComplete: (com.example.utils.DueSmsDispatchResult) -> Unit) {
        viewModelScope.launch {
            val result = com.example.work.DueReminderWorker.runDueRemindersNow(getApplication())
            onComplete(result)
        }
    }

    fun deleteCustomer(
        customer: CustomerEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.deleteCustomer(customer)
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    // Transaction Actions
    fun addTransaction(
        customerId: Long,
        transactionType: String, // "I_PAID" or "I_RECEIVED"
        amount: Double,
        comment: String,
        category: String,
        paymentMode: String,
        dateTimestamp: Long = System.currentTimeMillis(),
        attachmentPath: String? = null,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.insertTransaction(
                        TransactionEntity(
                            customerId = customerId,
                            transactionType = transactionType,
                            amount = amount,
                            comment = comment.trim(),
                            category = category,
                            paymentMode = paymentMode,
                            dateTimestamp = dateTimestamp,
                            attachmentPath = attachmentPath
                        )
                    )
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun updateTransaction(
        transaction: TransactionEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.updateTransaction(transaction)
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun deleteTransaction(
        transaction: TransactionEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.deleteTransaction(transaction)
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun removeTransactionImage(
        transaction: TransactionEntity,
        imagePathToRemove: String,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val remaining = transaction.attachmentPath
                        .orEmpty()
                        .split("|")
                        .map { it.trim() }
                        .filter { it.isNotBlank() && it != imagePathToRemove.trim() }
                    val updatedPath = if (remaining.isNotEmpty()) remaining.joinToString("|") else null
                    repository.updateTransaction(transaction.copy(attachmentPath = updatedPath))
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    // Monthly Expense Actions
    fun addExpense(
        monthYear: String,
        title: String,
        category: String,
        amount: Double,
        notes: String = "",
        attachmentPath: String? = null,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.insertExpense(
                        MonthlyExpenseEntity(
                            monthYear = monthYear,
                            title = title.trim(),
                            category = category,
                            amount = amount,
                            notes = notes.trim(),
                            attachmentPath = attachmentPath
                        )
                    )
                }
                syncMonthlyExpensesToLedger()
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun updateExpense(
        expense: MonthlyExpenseEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.updateExpense(expense)
                }
                syncMonthlyExpensesToLedger()
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun deleteExpense(
        expense: MonthlyExpenseEntity,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repository.deleteExpense(expense)
                }
                syncMonthlyExpensesToLedger()
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun saveMonthlyExpenseWithAttachment(
        monthYear: String,
        title: String,
        category: String,
        amount: Double,
        notes: String = "",
        rawAttachmentUri: String?,
        editingExpense: MonthlyExpenseEntity? = null,
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val permanentPath = if (!rawAttachmentUri.isNullOrBlank()) {
                        if (rawAttachmentUri.startsWith(context.filesDir.absolutePath) && File(rawAttachmentUri).exists()) {
                            rawAttachmentUri
                        } else {
                            com.example.utils.ImageUtils.compressAndSaveImage(context, rawAttachmentUri, "attachments") ?: rawAttachmentUri
                        }
                    } else null

                    if (editingExpense == null) {
                        repository.insertExpense(
                            MonthlyExpenseEntity(
                                monthYear = monthYear,
                                title = title.trim(),
                                category = category,
                                amount = amount,
                                notes = notes.trim(),
                                attachmentPath = permanentPath
                            )
                        )
                    } else {
                        repository.updateExpense(
                            editingExpense.copy(
                                title = title.trim(),
                                category = category,
                                amount = amount,
                                notes = notes.trim(),
                                attachmentPath = permanentPath
                            )
                        )
                    }
                    syncMonthlyExpensesToLedgerDirect()
                }
                onSuccess()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    suspend fun loadCustomerGalleryItems(customerId: Long): List<CustomerGalleryItem> = withContext(Dispatchers.IO) {
        com.example.ui.gallery.flattenCustomerGalleryItems(
            repository.getCustomerGalleryTransactionsDirect(customerId)
        )
    }

    suspend fun getCustomerTransactionYears(customerId: Long): List<Int> = withContext(Dispatchers.IO) {
        repository.getCustomerTransactionYearsDirect(customerId)
    }

    suspend fun computeCustomerPdfPeriodPreview(
        customerId: Long,
        filterMode: PdfDateFilterMode,
        selectedMonth: Int,
        selectedMonthYear: Int,
        selectedYearOnly: Int,
        startDateMillis: Long,
        endDateMillis: Long
    ): Triple<String, CustomerDetailTotalsTuple, Pair<Long, Long>> = withContext(Dispatchers.IO) {
        val (bounds, label) = resolvePdfPeriodBounds(
            filterMode = filterMode,
            selectedMonth = selectedMonth,
            selectedMonthYear = selectedMonthYear,
            selectedYearOnly = selectedYearOnly,
            startDateMillis = startDateMillis,
            endDateMillis = endDateMillis
        )
        val totals = repository.getCustomerPeriodTotalsDirect(customerId, bounds.first, bounds.second)
        Triple(label, totals, bounds)
    }

    suspend fun exportCustomerPdf(
        context: android.content.Context,
        customer: CustomerEntity,
        filterMode: PdfDateFilterMode,
        selectedMonth: Int,
        selectedMonthYear: Int,
        selectedYearOnly: Int,
        startDateMillis: Long,
        endDateMillis: Long
    ): File? = withContext(Dispatchers.IO) {
        val (bounds, label) = resolvePdfPeriodBounds(
            filterMode = filterMode,
            selectedMonth = selectedMonth,
            selectedMonthYear = selectedMonthYear,
            selectedYearOnly = selectedYearOnly,
            startDateMillis = startDateMillis,
            endDateMillis = endDateMillis
        )
        val periodTransactions = repository.getCustomerTransactionsInRangeDirect(
            customerId = customer.id,
            startMillis = bounds.first,
            endMillis = bounds.second
        )
        if (periodTransactions.isEmpty()) return@withContext null
        PdfReportExporter.generateCustomerLedgerPdf(
            context = context,
            customerName = customer.name,
            mobileNumber = customer.mobileNumber,
            transactions = periodTransactions,
            periodLabel = label
        )
    }

    suspend fun exportMonthlyReportPdf(
        context: android.content.Context,
        monthYear: String,
        readableMonthLabel: String
    ): File = withContext(Dispatchers.IO) {
        val expenses = repository.getMonthlyExpensesByMonthDirect(monthYear)
        val monthExpensesTotal = expenses.sumOf { it.amount }
        val summary = repository.getDashboardSummaryTupleDirect()
        PdfReportExporter.generateMonthlyReportPdf(
            context = context,
            monthPeriodStr = readableMonthLabel,
            monthExpensesTotal = monthExpensesTotal,
            monthExpenses = expenses,
            totalYouWillReceive = summary.totalYouWillReceive,
            totalYouNeedToPay = summary.totalYouNeedToPay,
            totalCustomersCount = summary.totalCustomersCount
        )
    }

    private fun resolvePdfPeriodBounds(
        filterMode: PdfDateFilterMode,
        selectedMonth: Int,
        selectedMonthYear: Int,
        selectedYearOnly: Int,
        startDateMillis: Long,
        endDateMillis: Long
    ): Pair<Pair<Long, Long>, String> {
        val monthNames = arrayOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )
        return when (filterMode) {
            PdfDateFilterMode.ALL -> (0L to Long.MAX_VALUE) to "All Available Dates"
            PdfDateFilterMode.SPECIFIC_MONTH -> {
                val safeMonth = selectedMonth.coerceIn(0, 11)
                val startCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedMonthYear)
                    set(Calendar.MONTH, safeMonth)
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val endCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedMonthYear)
                    set(Calendar.MONTH, safeMonth)
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                    set(Calendar.HOUR_OF_DAY, 23)
                    set(Calendar.MINUTE, 59)
                    set(Calendar.SECOND, 59)
                    set(Calendar.MILLISECOND, 999)
                }
                (startCal.timeInMillis to endCal.timeInMillis) to "${monthNames[safeMonth]} $selectedMonthYear"
            }
            PdfDateFilterMode.SPECIFIC_YEAR -> {
                val startCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedYearOnly)
                    set(Calendar.MONTH, 0)
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val endCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedYearOnly)
                    set(Calendar.MONTH, 11)
                    set(Calendar.DAY_OF_MONTH, 31)
                    set(Calendar.HOUR_OF_DAY, 23)
                    set(Calendar.MINUTE, 59)
                    set(Calendar.SECOND, 59)
                    set(Calendar.MILLISECOND, 999)
                }
                (startCal.timeInMillis to endCal.timeInMillis) to "Year $selectedYearOnly"
            }
            PdfDateFilterMode.DATE_RANGE -> {
                val rawStart = minOf(startDateMillis, endDateMillis)
                val rawEnd = maxOf(startDateMillis, endDateMillis)
                val startCal = Calendar.getInstance().apply {
                    timeInMillis = rawStart
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val endCal = Calendar.getInstance().apply {
                    timeInMillis = rawEnd
                    set(Calendar.HOUR_OF_DAY, 23)
                    set(Calendar.MINUTE, 59)
                    set(Calendar.SECOND, 59)
                    set(Calendar.MILLISECOND, 999)
                }
                val startLabel = LedgerDateFormatter.formatDateWithYear(startCal.timeInMillis)
                val endLabel = LedgerDateFormatter.formatDateWithYear(endCal.timeInMillis)
                val label = if (startLabel == endLabel) startLabel else "$startLabel – $endLabel"
                (startCal.timeInMillis to endCal.timeInMillis) to label
            }
        }
    }

    fun syncMonthlyExpensesToLedger() {
        viewModelScope.launch(Dispatchers.IO) {
            syncMonthlyExpensesToLedgerDirect()
        }
    }

    private suspend fun syncMonthlyExpensesToLedgerDirect() {
        val groupedTotals = repository.getGroupedMonthTotalsDirect()
        val deductionCustomers = repository.getDeductionCustomersDirect()

        repository.runInTransaction {
            groupedTotals.forEach { tuple ->
                val totalExpense = tuple.totalAmount
                val readableMonth = LedgerDateFormatter.formatReadableMonthYear(tuple.monthYear)
                val customerName = "$readableMonth Deduction"
                val existingCustomer = deductionCustomers.find { it.name.equals(customerName, ignoreCase = true) }

                if (totalExpense > 0.0) {
                    if (existingCustomer == null) {
                        val newCustId = repository.insertCustomer(
                            CustomerEntity(
                                name = customerName,
                                mobileNumber = "System Expense",
                                address = "Store Operational Expenses",
                                notes = "Auto-added monthly expense total for $readableMonth",
                                collectToday = false
                            )
                        )
                        repository.insertTransaction(
                            TransactionEntity(
                                customerId = newCustId,
                                transactionType = "I_PAID",
                                amount = totalExpense,
                                comment = "Total Store Expense ($readableMonth)",
                                category = "Expense",
                                paymentMode = "AUTO"
                            )
                        )
                    } else {
                        val tx = repository.getTransactionsForCustomerDirect(existingCustomer.id).firstOrNull()
                        if (tx != null && tx.amount != totalExpense) {
                            repository.updateTransaction(tx.copy(amount = totalExpense, transactionType = "I_PAID"))
                        }
                    }
                } else if (existingCustomer != null) {
                    repository.deleteCustomer(existingCustomer)
                }
            }
        }
    }

    private fun restoreBase64JsonArrayToLocalPaths(context: android.content.Context, jsonArray: org.json.JSONArray?, subDir: String): String? {
        if (jsonArray == null || jsonArray.length() == 0) return null
        val savedPaths = mutableListOf<String>()

        for (i in 0 until jsonArray.length()) {
            val base64Str = jsonArray.optString(i, "").trim()
            if (base64Str.isNotBlank()) {
                val savedPath = com.example.utils.ImageUtils.compressAndSaveImage(context, base64Str, subDir)
                if (savedPath != null) {
                    savedPaths.add(savedPath)
                }
            }
        }
        return if (savedPaths.isNotEmpty()) savedPaths.joinToString("|") else null
    }

    private fun saveBase64ToLocalFile(base64Str: String?, subDir: String): String? {
        if (base64Str.isNullOrBlank()) return null
        val context = getApplication<android.app.Application>()
        return com.example.utils.ImageUtils.compressAndSaveImage(context, base64Str, subDir)
    }

    suspend fun getCurrentBackupSummary(): com.example.utils.BackupManager.BackupLedgerSummary {
        return com.example.utils.BackupManager.computeCurrentLedgerSummary(getApplication())
    }

    suspend fun exportAllDataJson(): String {
        return com.example.utils.BackupManager.exportDatabaseToJson(getApplication())
    }

    fun importAllDataJsonAsync(jsonString: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = importAllDataJson(jsonString)
            onResult(result)
        }
    }

    fun restoreFullBackupFromJson(
        jsonString: String,
        authViewModel: AuthViewModel?,
        onComplete: (FullBackupRestoreSummary) -> Unit
    ) {
        viewModelScope.launch {
            val summary = performFullBackupImportInternal(jsonString, authViewModel)
            onComplete(summary)
        }
    }

    fun resolvePendingProfileRestore(replace: Boolean, authViewModel: AuthViewModel) {
        val pending = _pendingProfileRestore.value ?: return
        _pendingProfileRestore.value = null
        if (!replace) return

        val ctx = getApplication<Application>()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val savedAvatarPath = if (!pending.profileImageBase64.isNullOrBlank()) {
                com.example.utils.ImageUtils.saveProfileAvatar(ctx, pending.profileImageBase64)
            } else null

            authViewModel.applyRestoredProfile(
                name = pending.name,
                businessName = pending.businessName,
                phone = pending.phone,
                email = pending.email,
                profileImagePath = savedAvatarPath
            )
        }
    }

    suspend fun importAllDataJson(jsonString: String): Boolean {
        return performFullBackupImportInternal(jsonString, authViewModel = null).success
    }

    internal suspend fun performFullBackupImportInternal(
        jsonString: String,
        authViewModel: AuthViewModel?
    ): FullBackupRestoreSummary = withContext(Dispatchers.IO) {
        val appCtx = getApplication<Application>()
        val result = try {
            jsonString.byteInputStream(Charsets.UTF_8).use { stream ->
                BackupManager.importBackupFromStream(
                    context = appCtx,
                    inputStream = stream,
                    sourceKey = "",
                    resumeFromCheckpoint = false,
                    trackProgress = false
                )
            }
        } catch (e: Exception) {
            BackupManager.StreamingRestoreResult(
                success = false,
                errorMessage = e.localizedMessage ?: "Invalid backup JSON"
            )
        }
        if (result.success) {
            result.profilePayload?.let { handleRestoredProfilePayload(it, authViewModel) }
            syncMonthlyExpensesToLedgerDirect()
        }
        buildRestoreSummary(appCtx, result)
    }

    fun getWhatsAppReminderText(customerName: String, netBalance: Double): String {
        val shopName = com.example.utils.DueReminderHelper.getShopDisplayName(getApplication())
        val shopFooter = shopName?.let { "\n- $it" } ?: ""
        return when {
            netBalance > 0.0 -> com.example.utils.DueReminderHelper.buildReminderMessage(
                customerName = customerName,
                netBalance = netBalance,
                dueDateMillis = null,
                businessName = shopName
            )
            netBalance < 0.0 -> {
                val amountFormatted = String.format(Locale.US, "₹%,.2f", kotlin.math.abs(netBalance))
                "Hello $customerName,\nLedger account summary: credit balance of $amountFormatted in your favor.\nThank you!$shopFooter"
            }
            else -> "Hello $customerName,\nYour ledger balance is settled (₹0.00).\nThank you!$shopFooter"
        }
    }
}

