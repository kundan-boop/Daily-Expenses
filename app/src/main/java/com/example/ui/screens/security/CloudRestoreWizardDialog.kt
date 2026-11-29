// Do not change applicationId or signing.
package com.example.ui.screens.security

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.security.DriveBackupMetadata
import com.example.security.EncryptedBackupCodec
import com.example.security.GoogleIdentityManager
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.BackupManager
import com.example.utils.LedgerDateFormatter
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * S2: Cloud Restore Wizard shown after signing in with Google (fresh install recovery)
 * or from Settings -> Google Drive Backups.
 */
@Composable
fun CloudRestoreWizardDialog(
    dailyExpenseViewModel: DailyExpenseViewModel,
    authViewModel: AuthViewModel,
    isExistingDataOnDevice: Boolean,
    preselectedBackup: DriveBackupMetadata? = null,
    onCompleted: (appLockPromptNeeded: Boolean) -> Unit,
    onDismissSkip: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val cloudBackups by dailyExpenseViewModel.cloudBackupsList.collectAsStateWithLifecycle()
    val loading by dailyExpenseViewModel.cloudBackupsLoading.collectAsStateWithLifecycle()
    val loadError by dailyExpenseViewModel.cloudBackupsError.collectAsStateWithLifecycle()
    val bfStatus by SecurityVault.bruteForceStatusFlow.collectAsStateWithLifecycle()

    var selectedBackup by remember(preselectedBackup) { mutableStateOf(preselectedBackup) }
    var useRecoveryCode by remember { mutableStateOf(false) }
    var secretInput by remember { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var accountMismatchEmail by remember { mutableStateOf<String?>(null) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var pendingAllowMismatch by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var restorePhase by remember { mutableStateOf("") }
    var restoredOutcome by remember { mutableStateOf<BackupManager.AtomicRestoreOutcome.Success?>(null) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        dailyExpenseViewModel.refreshCloudBackups()
    }

    LaunchedEffect(cloudBackups, preselectedBackup) {
        if (selectedBackup == null && cloudBackups.isNotEmpty()) {
            selectedBackup = preselectedBackup ?: cloudBackups.first()
        }
    }

    val waitRemainingMs = bfStatus.remainingWaitMillis(nowMillis)
    LaunchedEffect(bfStatus, waitRemainingMs > 0L) {
        while (bfStatus.remainingWaitMillis(System.currentTimeMillis()) > 0L) {
            nowMillis = System.currentTimeMillis()
            delay(500L)
        }
        nowMillis = System.currentTimeMillis()
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        authViewModel.suppressAutoLockOnce()
        if (res.resultCode == Activity.RESULT_OK) {
            val outcome = GoogleIdentityManager.handleAuthorizationResultIntent(context, res.data)
            if (outcome is GoogleIdentityManager.DriveAuthOutcome.Authorized) {
                selectedBackup = null
                dailyExpenseViewModel.refreshCloudBackups()
            } else if (outcome is GoogleIdentityManager.DriveAuthOutcome.Error) {
                actionError = outcome.message
            }
        }
    }

    fun switchGoogleAccount() {
        val act = context.findActivity() ?: return
        coroutineScope.launch {
            GoogleIdentityManager.signOut(context)
            when (val res = GoogleIdentityManager.signInWithGoogle(act)) {
                is GoogleIdentityManager.SignInOutcome.Success -> {
                    when (val authRes = GoogleIdentityManager.authorizeDriveScopes(context)) {
                        is GoogleIdentityManager.DriveAuthOutcome.Authorized -> {
                            selectedBackup = null
                            dailyExpenseViewModel.refreshCloudBackups()
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.ResolutionRequired -> {
                            authViewModel.suppressAutoLockOnce()
                            driveConsentLauncher.launch(
                                IntentSenderRequest.Builder(authRes.pendingIntentSender.intentSender).build()
                            )
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.Error -> actionError = authRes.message
                    }
                }
                is GoogleIdentityManager.SignInOutcome.Error -> actionError = res.message
                GoogleIdentityManager.SignInOutcome.MissingClientId ->
                    actionError = "Google Web Client ID is not configured."
                else -> Unit
            }
        }
    }

    fun executeCloudRestore(allowMismatch: Boolean) {
        val target = selectedBackup ?: return
        if (target.isEncrypted && secretInput.trim().isBlank()) {
            actionError = "Enter your backup passphrase or 24-character recovery code."
            return
        }
        isRestoring = true
        actionError = null
        restorePhase = "Downloading verified snapshot from Google Drive..."
        coroutineScope.launch {
            var stagedFile: File? = null
            try {
                val dlRes = dailyExpenseViewModel.downloadCloudBackupToStaging(target)
                if (dlRes.isFailure) {
                    isRestoring = false
                    actionError = dlRes.exceptionOrNull()?.message ?: "Download failed. Existing data unchanged."
                    return@launch
                }
                stagedFile = dlRes.getOrNull()
                if (stagedFile == null) {
                    isRestoring = false
                    actionError = "Empty backup downloaded."
                    return@launch
                }
                restorePhase = if (target.isEncrypted) {
                    "Decrypting & verifying full ledger integrity..."
                } else {
                    "Verifying & restoring ledger data..."
                }
                val mode = if (target.isEncrypted) {
                    if (useRecoveryCode) EncryptedBackupCodec.UnlockMode.RECOVERY_CODE
                    else EncryptedBackupCodec.UnlockMode.PASSPHRASE
                } else null

                val outcome = dailyExpenseViewModel.performAtomicCloudRestoreFromStagedFile(
                    stagedFile = stagedFile,
                    secret = if (target.isEncrypted) secretInput.trim() else null,
                    unlockMode = mode,
                    replaceExisting = true,
                    allowAccountMismatch = allowMismatch,
                    sourceLabel = "Google Drive (${target.name})",
                    authViewModel = authViewModel
                )
                isRestoring = false
                when (outcome) {
                    is BackupManager.AtomicRestoreOutcome.Success -> {
                        secretInput = ""
                        restoredOutcome = outcome
                    }
                    is BackupManager.AtomicRestoreOutcome.WrongCredentials -> {
                        nowMillis = System.currentTimeMillis()
                        actionError = outcome.message
                    }
                    is BackupManager.AtomicRestoreOutcome.AccountMismatch -> {
                        accountMismatchEmail = outcome.expectedMaskedEmail
                    }
                    is BackupManager.AtomicRestoreOutcome.Failure -> {
                        actionError = outcome.message
                    }
                }
            } finally {
                stagedFile?.delete()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isRestoring) onDismissSkip() },
        containerColor = c.card,
        shape = RoundedCornerShape(22.dp),
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isRestoring,
            dismissOnClickOutside = !isRestoring
        ),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .imePadding()
            .padding(horizontal = 14.dp)
            .testTag("cloud_restore_wizard_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (restoredOutcome != null) Icons.Default.Verified else Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = c.greenPrimary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (restoredOutcome != null) "Restore Complete" else "Restore Cloud Backup",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp,
                        color = c.textPrimary
                    )
                    if (googleAccount.maskedEmail.isNotBlank()) {
                        Text(
                            text = googleAccount.maskedEmail,
                            fontSize = 11.5.sp,
                            color = c.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val done = restoredOutcome
                if (done != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = c.greenTint,
                        border = BorderStroke(1.dp, c.greenBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "All records verified and restored cleanly:",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.greenPrimary
                            )
                            Text("• Customers: ${done.customerCount}", fontSize = 12.5.sp, color = c.textPrimary)
                            Text("• Transactions: ${done.transactionCount}", fontSize = 12.5.sp, color = c.textPrimary)
                            Text("• Monthly Expenses: ${done.expenseCount}", fontSize = 12.5.sp, color = c.textPrimary)
                            Text("• Attached Images: ${done.imageCount}", fontSize = 12.5.sp, color = c.textPrimary)
                            done.profilePayload?.let { prof ->
                                Text("• Store & Profile: ${prof.businessName} (${prof.name})", fontSize = 12.5.sp, color = c.textPrimary)
                            }
                            if (done.appLockPromptNeeded) {
                                Text(
                                    text = "Tip: App Lock was enabled on your previous phone. You can turn it back on in Security & App Lock.",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.blueAccent
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { switchGoogleAccount() },
                            enabled = !isRestoring,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.SwitchAccount, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Use a different Google account", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.blueAccent)
                        }
                    }

                    if (loading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = c.blueAccent)
                            Text("Checking Google Drive backups...", fontSize = 13.sp, color = c.textSecondary)
                        }
                    } else if (!loadError.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = c.redTint,
                            border = BorderStroke(1.dp, c.redBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(loadError!!, fontSize = 12.sp, color = c.redDebit, fontWeight = FontWeight.SemiBold)
                                OutlinedButton(
                                    onClick = { dailyExpenseViewModel.refreshCloudBackups() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    } else if (cloudBackups.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = c.surfaceSubtle,
                            border = BorderStroke(1.dp, c.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "No backups found in Google Drive for this account yet.",
                                fontSize = 12.5.sp,
                                color = c.textSecondary,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        Text(
                            text = "Select a backup (${cloudBackups.size} found):",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.textSecondary
                        )
                        cloudBackups.take(7).forEach { meta ->
                            val isSelected = selectedBackup?.fileId == meta.fileId
                            val sizeLabel = remember(meta.sizeBytes) {
                                when {
                                    meta.sizeBytes < 1024L -> "${meta.sizeBytes} B"
                                    meta.sizeBytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", meta.sizeBytes / 1024.0)
                                    else -> String.format(Locale.US, "%.1f MB", meta.sizeBytes / (1024.0 * 1024.0))
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) c.greenTint else c.surfaceSubtle,
                                border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) c.greenPrimary else c.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isRestoring) {
                                        selectedBackup = meta
                                        actionError = null
                                        accountMismatchEmail = null
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = { if (!isRestoring) selectedBackup = meta }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = LedgerDateFormatter.formatDateTimeWithYear(meta.modifiedTimeMillis),
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = c.textPrimary
                                            )
                                            if (meta.isEncrypted) {
                                                Surface(shape = RoundedCornerShape(5.dp), color = c.greenPrimary.copy(alpha = 0.16f)) {
                                                    Text(
                                                        text = s.encryptedBadge,
                                                        fontSize = 8.5.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = c.greenPrimary,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = "${meta.customerCount} customers • ${meta.transactionCount} entries • ${meta.imageCount} images • $sizeLabel",
                                            fontSize = 11.sp,
                                            color = c.textSecondary
                                        )
                                        if (meta.appVersionName.isNotBlank()) {
                                            Text("App v${meta.appVersionName}", fontSize = 10.sp, color = c.textMuted)
                                        }
                                    }
                                }
                            }
                        }

                        if (selectedBackup?.isEncrypted == true) {
                            if (waitRemainingMs > 0L) {
                                val waitSec = ((waitRemainingMs + 999L) / 1000L).coerceAtLeast(1L)
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = c.redTint,
                                    border = BorderStroke(1.dp, c.redBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (bfStatus.isHardLocked(nowMillis)) {
                                            "Too many wrong attempts. Locked for ${(waitSec + 59) / 60} min."
                                        } else {
                                            "Too many wrong attempts. Wait ${waitSec}s before retrying."
                                        },
                                        fontSize = 12.sp,
                                        color = c.redDebit,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = secretInput,
                                onValueChange = {
                                    secretInput = if (useRecoveryCode) it.uppercase() else it
                                    actionError = null
                                },
                                label = {
                                    Text(if (useRecoveryCode) s.recoveryCodeTitle else "Backup Passphrase or PIN")
                                },
                                placeholder = {
                                    Text(
                                        if (useRecoveryCode) "XXXX-XXXX-XXXX-XXXX-XXXX-XXXX" else "Enter passphrase",
                                        fontFamily = if (useRecoveryCode) FontFamily.Monospace else FontFamily.Default
                                    )
                                },
                                singleLine = true,
                                enabled = !isRestoring,
                                visualTransformation = if (showSecret || useRecoveryCode) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = if (useRecoveryCode) KeyboardType.Ascii else KeyboardType.Password
                                ),
                                trailingIcon = {
                                    if (!useRecoveryCode) {
                                        IconButton(onClick = { showSecret = !showSecret }, modifier = Modifier.size(48.dp)) {
                                            Icon(
                                                imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (showSecret) "Hide passphrase" else "Show passphrase",
                                                tint = c.textMuted
                                            )
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cloud_restore_secret_input")
                            )

                            TextButton(
                                onClick = {
                                    useRecoveryCode = !useRecoveryCode
                                    secretInput = ""
                                    actionError = null
                                },
                                enabled = !isRestoring,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    text = if (useRecoveryCode) s.usePassphrase else s.useRecoveryCode,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.blueAccent
                                )
                            }
                        }

                        if (!actionError.isNullOrBlank()) {
                            Text(actionError!!, fontSize = 12.sp, color = c.redDebit, fontWeight = FontWeight.SemiBold)
                        }

                        if (accountMismatchEmail != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = c.amberTint,
                                border = BorderStroke(1.dp, c.amberBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "This backup belongs to ${accountMismatchEmail}. Continue anyway?",
                                        fontSize = 12.sp,
                                        color = c.textPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Button(
                                        onClick = {
                                            accountMismatchEmail = null
                                            if (isExistingDataOnDevice) {
                                                pendingAllowMismatch = true
                                                showReplaceConfirm = true
                                            } else {
                                                executeCloudRestore(allowMismatch = true)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = c.amberAccent),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text("Restore Anyway", color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        if (showReplaceConfirm) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = c.amberTint,
                                border = BorderStroke(1.dp, c.amberBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "This phone already has ledger entries. Replace everything with the selected cloud backup?",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = c.textPrimary
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                showReplaceConfirm = false
                                                executeCloudRestore(allowMismatch = pendingAllowMismatch)
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = c.redDebit),
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text("Replace Everything", color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                        OutlinedButton(
                                            onClick = { showReplaceConfirm = false },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text(s.cancel)
                                        }
                                    }
                                }
                            }
                        }

                        if (isRestoring) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.greenPrimary)
                                Text(restorePhase, fontSize = 12.sp, color = c.textSecondary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val done = restoredOutcome
            if (done != null) {
                Button(
                    onClick = { onCompleted(done.appLockPromptNeeded) },
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cloud_restore_done_btn")
                ) {
                    Text(s.done, fontWeight = FontWeight.Bold, color = Color.White)
                }
            } else if (cloudBackups.isNotEmpty()) {
                Button(
                    onClick = {
                        if (isExistingDataOnDevice) {
                            pendingAllowMismatch = false
                            showReplaceConfirm = true
                        } else {
                            executeCloudRestore(allowMismatch = false)
                        }
                    },
                    enabled = !isRestoring && selectedBackup != null && waitRemainingMs <= 0L,
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cloud_restore_start_btn")
                ) {
                    Text("Restore Backup", fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        },
        dismissButton = {
            if (restoredOutcome == null) {
                TextButton(
                    onClick = {
                        secretInput = ""
                        onDismissSkip()
                    },
                    enabled = !isRestoring,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Skip for now", color = c.textMuted)
                }
            }
        }
    )
}
