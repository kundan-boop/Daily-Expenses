// Do not change applicationId or signing.
package com.example.ui.screens.settings

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.security.DriveBackupMetadata
import com.example.security.GoogleIdentityManager
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.screens.security.CloudRestoreWizardDialog
import com.example.ui.screens.security.SensitiveActionAuthDialog
import com.example.ui.screens.security.TwoFactorSetupSheet
import com.example.ui.screens.security.findActivity
import com.example.ui.theme.*
import com.example.utils.AppPreferencesManager
import com.example.utils.BackupState
import com.example.utils.DriveBackupStatus
import com.example.utils.LedgerDateFormatter
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun GoogleDriveSettingsSubScreen(
    authViewModel: AuthViewModel,
    dailyExpenseViewModel: DailyExpenseViewModel?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val driveBackupsList by (dailyExpenseViewModel?.driveBackupsList?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) })
    val driveFolderName by (dailyExpenseViewModel?.driveFolderName?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) })
    val backupStatus by (dailyExpenseViewModel?.backupStatus?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(DriveBackupStatus()) })
    val driveAutoBackupEnabled by AppPreferencesManager.driveAutoBackupEnabledFlow.collectAsStateWithLifecycle()

    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val protectionConfigured by SecurityVault.protectionConfiguredFlow.collectAsStateWithLifecycle()
    val cloudBackups by (dailyExpenseViewModel?.cloudBackupsList?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) })
    val cloudLoading by (dailyExpenseViewModel?.cloudBackupsLoading?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) })
    val cloudError by (dailyExpenseViewModel?.cloudBackupsError?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<String?>(null) })

    var isSyncing by remember { mutableStateOf(false) }
    var isGoogleConnecting by remember { mutableStateOf(false) }
    var isTestingConnection by remember { mutableStateOf(false) }
    var postRestoreSummary by remember { mutableStateOf<DailyExpenseViewModel.FullBackupRestoreSummary?>(null) }
    var showCloudRestoreWizard by remember { mutableStateOf(false) }
    var selectedCloudMeta by remember { mutableStateOf<DriveBackupMetadata?>(null) }
    var showTwoFactorSheet by remember { mutableStateOf(false) }
    var showSignOutAuthGate by remember { mutableStateOf(false) }
    var showDeleteCloudAuthGate by remember { mutableStateOf(false) }
    var showConfirmDeleteCloud by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        dailyExpenseViewModel?.refreshDriveBackupsList()
        dailyExpenseViewModel?.refreshCloudBackups()
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        authViewModel.suppressAutoLockOnce()
        isGoogleConnecting = false
        if (res.resultCode == Activity.RESULT_OK) {
            val outcome = GoogleIdentityManager.handleAuthorizationResultIntent(context, res.data)
            if (outcome is GoogleIdentityManager.DriveAuthOutcome.Authorized) {
                dailyExpenseViewModel?.refreshCloudBackups()
                Toast.makeText(context, "Google Drive Cloud Backup connected!", Toast.LENGTH_SHORT).show()
            } else if (outcome is GoogleIdentityManager.DriveAuthOutcome.Error) {
                Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun startGoogleSignIn(switchAccount: Boolean = false) {
        val act = context.findActivity()
        if (act == null) {
            Toast.makeText(context, "Unable to launch Google Sign-In", Toast.LENGTH_SHORT).show()
            return
        }
        if (!GoogleIdentityManager.isWebClientIdConfigured()) {
            Toast.makeText(context, "Set GOOGLE_WEB_CLIENT_ID in Secrets to enable Google Sign-In.", Toast.LENGTH_LONG).show()
            return
        }
        isGoogleConnecting = true
        coroutineScope.launch {
            if (switchAccount) {
                GoogleIdentityManager.signOut(context)
            }
            when (val res = GoogleIdentityManager.signInWithGoogle(act)) {
                is GoogleIdentityManager.SignInOutcome.Success -> {
                    when (val authRes = GoogleIdentityManager.authorizeDriveScopes(context)) {
                        is GoogleIdentityManager.DriveAuthOutcome.Authorized -> {
                            isGoogleConnecting = false
                            dailyExpenseViewModel?.refreshCloudBackups()
                            Toast.makeText(context, "Signed in as ${res.email}", Toast.LENGTH_SHORT).show()
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.ResolutionRequired -> {
                            authViewModel.suppressAutoLockOnce()
                            driveConsentLauncher.launch(
                                IntentSenderRequest.Builder(authRes.pendingIntentSender.intentSender).build()
                            )
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.Error -> {
                            isGoogleConnecting = false
                            Toast.makeText(context, authRes.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                is GoogleIdentityManager.SignInOutcome.Cancelled -> isGoogleConnecting = false
                is GoogleIdentityManager.SignInOutcome.NoAccountFound -> {
                    isGoogleConnecting = false
                    Toast.makeText(context, "No Google account found on device.", Toast.LENGTH_LONG).show()
                }
                is GoogleIdentityManager.SignInOutcome.MissingClientId -> {
                    isGoogleConnecting = false
                    Toast.makeText(context, "GOOGLE_WEB_CLIENT_ID not configured.", Toast.LENGTH_LONG).show()
                }
                is GoogleIdentityManager.SignInOutcome.Error -> {
                    isGoogleConnecting = false
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val selectDriveFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        authViewModel.suppressAutoLockOnce()
        uri?.let { folderUri ->
            dailyExpenseViewModel?.saveDriveFolderUri(folderUri)
            Toast.makeText(
                context,
                "Google Drive connected! Backups are stored in 'DailyExpenseBackups' folder.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    SettingsSubScreenScaffold(
        title = s.googleDriveTitle,
        subtitle = "Encrypted Google account cloud sync & 7-day snapshots",
        onBack = onBack
    ) {
        // 1. Google Account & OAuth Cloud Sync Card (S7)
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = c.card),
            border = BorderStroke(1.dp, c.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("google_account_connection_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.AccountCircle, contentDescription = null, tint = c.greenPrimary, modifier = Modifier.size(22.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Google Account & Connection", fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (googleAccount.signedIn && googleAccount.driveAuthorized) c.greenTint else c.cardElevated
                    ) {
                        Text(
                            text = when {
                                googleAccount.signedIn && googleAccount.driveAuthorized && protectionConfigured -> s.encryptedBadge
                                googleAccount.signedIn && googleAccount.driveAuthorized -> "CONNECTED"
                                googleAccount.signedIn -> "NEEDS DRIVE"
                                else -> "NOT SIGNED IN"
                            },
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (googleAccount.signedIn && googleAccount.driveAuthorized) c.greenPrimary else c.textMuted,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                if (googleAccount.signedIn) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceSubtle,
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = googleAccount.displayName.ifBlank { "Google Account" },
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.textPrimary
                            )
                            Text(
                                text = googleAccount.maskedEmail.ifBlank { googleAccount.email },
                                fontSize = 12.sp,
                                color = c.textSecondary
                            )
                            Text(
                                text = if (protectionConfigured) {
                                    "End-to-end encrypted with your backup passphrase & recovery code"
                                } else {
                                    "Recommended: Turn on backup passphrase encryption"
                                },
                                fontSize = 11.sp,
                                color = if (protectionConfigured) c.greenPrimary else c.amberAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (!protectionConfigured) {
                        Button(
                            onClick = { showTwoFactorSheet = true },
                            colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("drive_enable_encryption_btn")
                        ) {
                            Icon(Icons.Default.EnhancedEncryption, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Turn On Backup Encryption (2FA)", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }

                    if (!googleAccount.driveAuthorized) {
                        Button(
                            onClick = { startGoogleSignIn(switchAccount = false) },
                            enabled = !isGoogleConnecting,
                            colors = ButtonDefaults.buttonColors(containerColor = c.blueAccent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text("Grant Google Drive Backup Access", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isTestingConnection) return@OutlinedButton
                                    isTestingConnection = true
                                    dailyExpenseViewModel?.testGoogleDriveConnection { res ->
                                        isTestingConnection = false
                                        val msg = res.fold(
                                            onSuccess = { email -> "Google Drive connected ($email)" },
                                            onFailure = { err -> err.message ?: "Connection check failed" }
                                        )
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, c.blueAccent),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("test_drive_connection_btn")
                            ) {
                                Icon(Icons.Default.WifiTethering, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isTestingConnection) "Testing..." else "Test Connection", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.blueAccent, maxLines = 1)
                            }

                            OutlinedButton(
                                onClick = { startGoogleSignIn(switchAccount = true) },
                                enabled = !isGoogleConnecting,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.SwitchAccount, contentDescription = null, tint = c.textPrimary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Switch Account", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (protectionConfigured) {
                            OutlinedButton(
                                onClick = {
                                    dailyExpenseViewModel?.encryptExistingLocalBackupsNow { count ->
                                        Toast.makeText(
                                            context,
                                            if (count > 0) "Encrypted $count local backup file(s)." else "All local backups are already encrypted.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Lock, contentDescription = null, tint = c.greenPrimary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Encrypt Local Files", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = c.greenPrimary, maxLines = 1)
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                if (protectionConfigured) {
                                    showSignOutAuthGate = true
                                } else {
                                    coroutineScope.launch {
                                        GoogleIdentityManager.signOut(context)
                                        dailyExpenseViewModel?.refreshCloudBackups()
                                        Toast.makeText(context, "Signed out of Google.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, c.redBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("google_sign_out_btn")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = c.redDebit, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Sign Out", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.redDebit, maxLines = 1)
                        }
                    }
                } else {
                    Text(
                        text = "Sign in with Google to automatically store encrypted ledger backups in your private Drive app folder for instant recovery on a new phone.",
                        fontSize = 12.sp,
                        color = c.textMuted
                    )
                    Button(
                        onClick = { startGoogleSignIn(switchAccount = false) },
                        enabled = !isGoogleConnecting,
                        colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("google_settings_signin_btn")
                    ) {
                        Icon(Icons.Default.AccountCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isGoogleConnecting) "Signing in..." else s.signInWithGoogle, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }

        // 2. Cloud Drive Snapshots (appDataFolder) Card (S7)
        if (googleAccount.signedIn && googleAccount.driveAuthorized) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = c.card),
                border = BorderStroke(1.dp, c.border),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("google_cloud_snapshots_card")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Cloud Drive Backups", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                        IconButton(
                            onClick = { dailyExpenseViewModel?.refreshCloudBackups() },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh cloud backups", tint = c.blueAccent)
                        }
                    }

                    Button(
                        onClick = {
                            if (isSyncing) return@Button
                            isSyncing = true
                            dailyExpenseViewModel?.triggerDriveAutoBackupNow { success ->
                                isSyncing = false
                                Toast.makeText(
                                    context,
                                    if (success) "Encrypted cloud backup uploaded!" else "Could not sync cloud backup.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = !isSyncing,
                        colors = ButtonDefaults.buttonColors(containerColor = c.blueAccent),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isSyncing) "Backing up..." else "Back Up to Cloud Now",
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    if (cloudLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = c.blueAccent)
                            Text("Loading cloud snapshots...", fontSize = 12.sp, color = c.textMuted)
                        }
                    } else if (!cloudError.isNullOrBlank()) {
                        Text(cloudError!!, fontSize = 12.sp, color = c.redDebit)
                    } else if (cloudBackups.isEmpty()) {
                        Text("No cloud snapshots stored yet.", fontSize = 12.sp, color = c.textMuted)
                    } else {
                        cloudBackups.take(7).forEach { meta ->
                            val sizeStr = remember(meta.sizeBytes) {
                                when {
                                    meta.sizeBytes < 1024L -> "${meta.sizeBytes} B"
                                    meta.sizeBytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", meta.sizeBytes / 1024.0)
                                    else -> String.format(Locale.US, "%.1f MB", meta.sizeBytes / (1024.0 * 1024.0))
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(c.cardElevated, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = LedgerDateFormatter.formatDateTimeWithYear(meta.modifiedTimeMillis),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = c.textPrimary
                                        )
                                        if (meta.isEncrypted) {
                                            Surface(shape = RoundedCornerShape(4.dp), color = c.greenTint) {
                                                Text(
                                                    text = s.encryptedBadge,
                                                    fontSize = 8.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = c.greenPrimary,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "${meta.customerCount} customers • ${meta.transactionCount} entries • $sizeStr",
                                        fontSize = 10.5.sp,
                                        color = c.textMuted
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        selectedCloudMeta = meta
                                        showCloudRestoreWizard = true
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, c.blueAccent),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(s.restore, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = c.blueAccent)
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                if (protectionConfigured) showDeleteCloudAuthGate = true
                                else showConfirmDeleteCloud = true
                            },
                            border = BorderStroke(1.dp, c.redBorder),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("delete_cloud_backups_btn")
                        ) {
                            Icon(Icons.Default.DeleteForever, contentDescription = null, tint = c.redDebit, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Delete All Cloud Backups", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.redDebit)
                        }
                    }
                }
            }
        }

        // 3. Existing SAF Drive Folder Connection Card (preserved intact)
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = c.card),
            border = BorderStroke(1.dp, c.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.AddToDrive, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(22.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Drive Folder Connection", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (driveFolderName != null) c.greenTint else c.cardElevated
                    ) {
                        Text(
                            text = if (driveFolderName != null) "CONNECTED" else "NOT SET",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (driveFolderName != null) c.greenPrimary else c.textMuted,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                BackupStateStatusBanner(
                    state = backupStatus.state,
                    successText = backupStatus.lastBackupFormatted?.let { "Last synced: $it (Up to date)" }
                        ?: "Drive auto-backup active & up to date",
                    offlineText = "Offline: Backup queued, will upload automatically when online",
                    failedText = "Sync failed: ${backupStatus.errorMessage ?: "Retry required"}",
                    inProgressText = "Uploading verified backup to DailyExpenseBackups...",
                    notConfiguredText = "Select your Google Drive folder to enable automatic 7-day folder backups"
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Auto-Backup to Drive", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                        Text("Keep 7 daily snapshots & overwrite older backups only after verified write", fontSize = 11.5.sp, color = c.textMuted)
                    }
                    Switch(
                        checked = driveAutoBackupEnabled,
                        onCheckedChange = { enabled ->
                            AppPreferencesManager.setDriveAutoBackupEnabled(context, enabled)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = c.blueAccent,
                            uncheckedThumbColor = c.textMuted,
                            uncheckedTrackColor = c.border
                        )
                    )
                }

                if (driveFolderName != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = c.cardElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FolderSpecial, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(driveFolderName ?: "Selected Drive Folder", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Target: DailyExpenseBackups/", fontSize = 10.sp, color = c.textMuted)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                authViewModel.suppressAutoLockOnce()
                                selectDriveFolderLauncher.launch(null)
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, c.borderStrong),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Change Folder", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.textPrimary, maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = {
                                dailyExpenseViewModel?.clearDriveFolderUri()
                                Toast.makeText(context, "Disconnected Google Drive folder.", Toast.LENGTH_SHORT).show()
                            },
                            border = BorderStroke(1.dp, c.borderStrong),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.LinkOff, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Disconnect", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.textSecondary, maxLines = 1)
                        }
                    }

                    Button(
                        onClick = {
                            if (isSyncing) return@Button
                            isSyncing = true
                            dailyExpenseViewModel?.triggerDriveAutoBackupNow { success ->
                                isSyncing = false
                                Toast.makeText(
                                    context,
                                    if (success) "Verified backup saved to Google Drive!" else "Failed to upload Drive backup",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        enabled = !isSyncing && backupStatus.state != BackupState.IN_PROGRESS,
                        colors = ButtonDefaults.buttonColors(containerColor = c.blueAccent),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Sync to Google Drive Now", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                } else {
                    Button(
                        onClick = {
                            authViewModel.suppressAutoLockOnce()
                            selectDriveFolderLauncher.launch(null)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = c.blueAccent),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Select Google Drive Folder", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }

        // 4. 7-Day Drive Folder Snapshot History (preserved intact)
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = c.card),
            border = BorderStroke(1.dp, c.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Drive Folder Snapshots (Max 7 Days)", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                    Surface(shape = RoundedCornerShape(6.dp), color = c.cardElevated) {
                        Text("${driveBackupsList.size} / 7", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = c.blueAccent, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }

                if (driveBackupsList.isEmpty()) {
                    Text(
                        text = if (driveFolderName != null) "No Drive folder snapshots found yet. Tap 'Sync to Google Drive Now' above." else "Connect a Google Drive folder to see folder backup history.",
                        fontSize = 12.sp,
                        color = c.textMuted
                    )
                } else {
                    driveBackupsList.take(7).forEach { driveBackup ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(c.cardElevated, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.CloudDone, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(driveBackup.dateDisplay, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                                    Text(driveBackup.fileSizeStr, fontSize = 10.5.sp, color = c.textMuted)
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    authViewModel.suppressAutoLockOnce()
                                    val vm = dailyExpenseViewModel
                                    if (vm == null) {
                                        Toast.makeText(context, "Restore service unavailable", Toast.LENGTH_SHORT).show()
                                    } else {
                                        vm.restoreBackupFromUri(driveBackup.uri, authViewModel) { summary ->
                                            postRestoreSummary = summary
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, c.blueAccent),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Restore, contentDescription = "Restore Drive Backup", tint = c.blueAccent, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(s.restore, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = c.blueAccent)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCloudRestoreWizard && dailyExpenseViewModel != null) {
        CloudRestoreWizardDialog(
            dailyExpenseViewModel = dailyExpenseViewModel,
            authViewModel = authViewModel,
            isExistingDataOnDevice = true,
            preselectedBackup = selectedCloudMeta,
            onCompleted = { showCloudRestoreWizard = false },
            onDismissSkip = { showCloudRestoreWizard = false }
        )
    }

    if (showTwoFactorSheet) {
        TwoFactorSetupSheet(
            authViewModel = authViewModel,
            dailyExpenseViewModel = dailyExpenseViewModel,
            onCompleted = {
                showTwoFactorSheet = false
                dailyExpenseViewModel?.triggerDriveAutoBackupNow()
            },
            onDismiss = { showTwoFactorSheet = false }
        )
    }

    if (showSignOutAuthGate) {
        SensitiveActionAuthDialog(
            actionTitle = "Sign Out of Google?",
            actionDescription = "Verify your identity before disconnecting your Google account from cloud backup.",
            allowBiometricConvenience = true,
            onVerified = {
                showSignOutAuthGate = false
                coroutineScope.launch {
                    GoogleIdentityManager.signOut(context)
                    dailyExpenseViewModel?.refreshCloudBackups()
                    Toast.makeText(context, "Signed out of Google.", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { showSignOutAuthGate = false }
        )
    }

    if (showDeleteCloudAuthGate) {
        SensitiveActionAuthDialog(
            actionTitle = "Verify Before Deleting Cloud Backups",
            actionDescription = "This permanently deletes all cloud backups stored in Google Drive for your account.",
            allowBiometricConvenience = true,
            onVerified = {
                showDeleteCloudAuthGate = false
                showConfirmDeleteCloud = true
            },
            onDismiss = { showDeleteCloudAuthGate = false }
        )
    }

    if (showConfirmDeleteCloud) {
        AlertDialog(
            onDismissRequest = { showConfirmDeleteCloud = false },
            containerColor = c.card,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Delete Cloud Backups?", fontWeight = FontWeight.ExtraBold, color = c.redDebit) },
            text = { Text("All backups saved in your Google Drive app folder will be permanently deleted. Data on this phone stays untouched.", color = c.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDeleteCloud = false
                        dailyExpenseViewModel?.deleteAllCloudBackups { res ->
                            val msg = res.fold(
                                onSuccess = { n -> "Deleted $n cloud backup(s)." },
                                onFailure = { e -> e.message ?: "Failed to delete cloud backups." }
                            )
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.redDebit)
                ) {
                    Text("Delete All", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDeleteCloud = false }) { Text(s.cancel) }
            }
        )
    }

    postRestoreSummary?.let { summary ->
        RestoreSummaryDialog(
            summary = summary,
            onDismiss = { postRestoreSummary = null }
        )
    }
}
