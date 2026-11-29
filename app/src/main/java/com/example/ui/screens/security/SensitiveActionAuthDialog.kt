// Do not change applicationId or signing.
package com.example.ui.screens.security

import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.security.EncryptedBackupCodec
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.BackupManager
import com.example.utils.BiometricAuthManager
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.delay

internal tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

internal tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * S6 Gate: Requires re-authentication (Backup Passphrase / Recovery Code, or Phone Biometric/Device Lock
 * when raw passphrase is not required for re-wrapping) before sensitive security or export actions.
 */
@Composable
fun SensitiveActionAuthDialog(
    actionTitle: String,
    actionDescription: String,
    allowBiometricConvenience: Boolean = true,
    onVerified: (verifiedPassphraseOrNull: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val googleState by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val bfStatus by SecurityVault.bruteForceStatusFlow.collectAsStateWithLifecycle()
    val isPinMode = remember { SecurityVault.isBackupPinMode(context) }

    var useRecoveryCode by remember { mutableStateOf(false) }
    var secretInput by remember { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val waitRemainingMs = bfStatus.remainingWaitMillis(nowMillis)
    LaunchedEffect(bfStatus, waitRemainingMs > 0L) {
        while (bfStatus.remainingWaitMillis(System.currentTimeMillis()) > 0L) {
            nowMillis = System.currentTimeMillis()
            delay(500L)
        }
        nowMillis = System.currentTimeMillis()
    }

    val biometricAvailable = remember(context, allowBiometricConvenience) {
        allowBiometricConvenience &&
            context.findFragmentActivity() != null &&
            BiometricAuthManager.isBiometricOrDeviceLockAvailable(context)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.card,
        shape = RoundedCornerShape(20.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .imePadding()
            .padding(horizontal = 18.dp)
            .testTag("sensitive_action_auth_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = c.greenPrimary)
                Text(
                    text = actionTitle,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                    color = c.textPrimary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = actionDescription,
                    fontSize = 13.sp,
                    color = c.textSecondary
                )

                if (googleState.signedIn && googleState.maskedEmail.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = c.cardElevated,
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.AccountCircle, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Account: ${googleState.maskedEmail}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.textPrimary
                            )
                        }
                    }
                }

                if (waitRemainingMs > 0L) {
                    val waitSec = ((waitRemainingMs + 999L) / 1000L).coerceAtLeast(1L)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = c.redTint,
                        border = BorderStroke(1.dp, c.redBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Timer, contentDescription = null, tint = c.redDebit, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (bfStatus.isHardLocked(nowMillis)) {
                                    "Too many wrong attempts. Locked for ${(waitSec + 59) / 60} min (${waitSec}s)."
                                } else {
                                    "Too many attempts. Wait ${waitSec}s before retrying."
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.redDebit
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = secretInput,
                    onValueChange = {
                        secretInput = if (useRecoveryCode) it.uppercase() else it
                        errorMsg = null
                    },
                    label = {
                        Text(
                            if (useRecoveryCode) s.recoveryCodeTitle
                            else if (isPinMode) "Backup PIN"
                            else "Backup Passphrase"
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showSecret || useRecoveryCode) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when {
                            useRecoveryCode -> KeyboardType.Ascii
                            isPinMode -> KeyboardType.NumberPassword
                            else -> KeyboardType.Password
                        }
                    ),
                    trailingIcon = {
                        if (!useRecoveryCode) {
                            IconButton(
                                onClick = { showSecret = !showSecret },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showSecret) "Hide secret" else "Show secret",
                                    tint = c.textMuted
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sensitive_auth_secret_input")
                )

                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.redDebit
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            useRecoveryCode = !useRecoveryCode
                            secretInput = ""
                            errorMsg = null
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = if (useRecoveryCode) s.usePassphrase else s.useRecoveryCode,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.blueAccent
                        )
                    }

                    if (biometricAvailable) {
                        TextButton(
                            onClick = {
                                val act = context.findFragmentActivity() ?: return@TextButton
                                BiometricAuthManager.promptBiometricOrDeviceLock(
                                    activity = act,
                                    title = actionTitle,
                                    subtitle = "Confirm device biometric or screen lock",
                                    onSuccess = {
                                        secretInput = ""
                                        onVerified(null)
                                    },
                                    onError = { msg -> errorMsg = msg }
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Fingerprint, contentDescription = null, tint = c.greenPrimary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Biometric", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.greenPrimary)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = secretInput.trim()
                    if (trimmed.isBlank()) {
                        errorMsg = "Enter your passphrase or recovery code."
                        return@Button
                    }
                    val ok = if (useRecoveryCode) {
                        SecurityVault.verifyRecoveryCode(context, trimmed)
                    } else {
                        SecurityVault.verifyPassphrase(context, trimmed)
                    }
                    if (ok) {
                        val verifiedSecret = if (useRecoveryCode) null else trimmed
                        secretInput = ""
                        onVerified(verifiedSecret)
                    } else {
                        nowMillis = System.currentTimeMillis()
                        errorMsg = "Incorrect credentials. Please check and try again."
                    }
                },
                enabled = waitRemainingMs <= 0L,
                colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("sensitive_auth_confirm_btn")
            ) {
                Text("Verify", fontWeight = FontWeight.Bold, color = Color.White)
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    secretInput = ""
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(s.cancel, color = c.textMuted)
            }
        }
    )
}

/**
 * Unlock & atomic restore dialog for encrypted local or imported backup files.
 */
@Composable
fun EncryptedFileUnlockDialog(
    request: DailyExpenseViewModel.PendingEncryptedRestore,
    dailyExpenseViewModel: DailyExpenseViewModel,
    authViewModel: AuthViewModel,
    onCompleted: (DailyExpenseViewModel.FullBackupRestoreSummary) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val bfStatus by SecurityVault.bruteForceStatusFlow.collectAsStateWithLifecycle()

    var useRecoveryCode by remember { mutableStateOf(false) }
    var secretInput by remember { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }
    var replaceExisting by remember(request) { mutableStateOf(request.defaultReplaceExisting) }
    var accountMismatchEmail by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val waitRemainingMs = bfStatus.remainingWaitMillis(nowMillis)
    LaunchedEffect(bfStatus, waitRemainingMs > 0L) {
        while (bfStatus.remainingWaitMillis(System.currentTimeMillis()) > 0L) {
            nowMillis = System.currentTimeMillis()
            delay(500L)
        }
        nowMillis = System.currentTimeMillis()
    }

    fun startRestore(allowMismatch: Boolean) {
        val trimmed = secretInput.trim()
        if (trimmed.isBlank()) {
            errorMsg = "Enter your passphrase or recovery code."
            return
        }
        isWorking = true
        errorMsg = null
        val mode = if (useRecoveryCode) {
            EncryptedBackupCodec.UnlockMode.RECOVERY_CODE
        } else {
            EncryptedBackupCodec.UnlockMode.PASSPHRASE
        }
        dailyExpenseViewModel.restoreEncryptedStagingFile(
            request = request,
            secret = trimmed,
            unlockMode = mode,
            replaceExisting = replaceExisting,
            allowAccountMismatch = allowMismatch,
            authViewModel = authViewModel
        ) { outcome ->
            isWorking = false
            when (outcome) {
                is BackupManager.AtomicRestoreOutcome.Success -> {
                    secretInput = ""
                    Toast.makeText(
                        context,
                        "Verified restore complete: ${outcome.customerCount} customers, ${outcome.transactionCount} entries",
                        Toast.LENGTH_LONG
                    ).show()
                    val summary = DailyExpenseViewModel.FullBackupRestoreSummary(
                        success = true,
                        customersAdded = outcome.customerCount,
                        transactionsAdded = outcome.transactionCount,
                        expensesAdded = outcome.expenseCount,
                        hasProfileInBackup = outcome.profilePayload != null,
                        totalCustomers = outcome.customerCount,
                        totalTransactions = outcome.transactionCount,
                        totalImages = outcome.imageCount
                    )
                    request.onComplete(summary)
                    onCompleted(summary)
                }
                is BackupManager.AtomicRestoreOutcome.WrongCredentials -> {
                    nowMillis = System.currentTimeMillis()
                    errorMsg = outcome.message
                }
                is BackupManager.AtomicRestoreOutcome.AccountMismatch -> {
                    accountMismatchEmail = outcome.expectedMaskedEmail
                }
                is BackupManager.AtomicRestoreOutcome.Failure -> {
                    errorMsg = outcome.message
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isWorking) onDismiss() },
        containerColor = c.card,
        shape = RoundedCornerShape(20.dp),
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isWorking,
            dismissOnClickOutside = !isWorking
        ),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 480.dp)
            .imePadding()
            .padding(horizontal = 16.dp)
            .testTag("encrypted_file_unlock_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.EnhancedEncryption, contentDescription = null, tint = c.greenPrimary)
                Column {
                    Text(s.unlockBackupTitle, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = c.textPrimary)
                    Text(request.sourceLabel, fontSize = 11.5.sp, color = c.textMuted)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val h = request.preview.header
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = c.surfaceSubtle,
                    border = BorderStroke(1.dp, c.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Backup Contents", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
                            Surface(shape = RoundedCornerShape(6.dp), color = c.greenTint) {
                                Text(
                                    text = s.encryptedBadge,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = c.greenPrimary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = "${request.preview.customerCount} customers • ${request.preview.transactionCount} entries • ${request.preview.imageCount} images",
                            fontSize = 12.sp,
                            color = c.textSecondary
                        )
                        if (h != null && h.maskedEmail.isNotBlank()) {
                            Text(
                                text = "Created with Google: ${h.maskedEmail}",
                                fontSize = 11.sp,
                                color = c.textMuted
                            )
                        }
                    }
                }

                if (!request.defaultReplaceExisting) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.amberTint,
                        border = BorderStroke(1.dp, c.amberBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = if (replaceExisting) "Replace all current data" else "Merge into existing data",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )
                                Text(
                                    text = if (replaceExisting) "Clears current device ledger after backup verification passes" else "Adds missing records alongside current data",
                                    fontSize = 10.5.sp,
                                    color = c.textSecondary
                                )
                            }
                            Switch(
                                checked = replaceExisting,
                                onCheckedChange = { replaceExisting = it }
                            )
                        }
                    }
                }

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
                                "Locked after too many wrong attempts. Try again in ${(waitSec + 59) / 60} min."
                            } else {
                                "Too many wrong attempts. Wait ${waitSec}s before trying again."
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.redDebit,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = secretInput,
                    onValueChange = {
                        secretInput = if (useRecoveryCode) it.uppercase() else it
                        errorMsg = null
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
                    enabled = !isWorking,
                    visualTransformation = if (showSecret || useRecoveryCode) VisualTransformation.None else PasswordVisualTransformation(),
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
                        .testTag("encrypted_unlock_input")
                )

                TextButton(
                    onClick = {
                        useRecoveryCode = !useRecoveryCode
                        secretInput = ""
                        errorMsg = null
                    },
                    enabled = !isWorking,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (useRecoveryCode) s.usePassphrase else s.useRecoveryCode,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.blueAccent
                    )
                }

                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.redDebit
                    )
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
                                text = "This backup was created with ${accountMismatchEmail}. Continue restoring anyway?",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.textPrimary
                            )
                            Button(
                                onClick = {
                                    accountMismatchEmail = null
                                    startRestore(allowMismatch = true)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = c.amberAccent),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Continue & Restore", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (isWorking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.greenPrimary)
                        Text("Decrypting & verifying full backup...", fontSize = 12.sp, color = c.textSecondary)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { startRestore(allowMismatch = false) },
                enabled = !isWorking && waitRemainingMs <= 0L,
                colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("encrypted_unlock_confirm_btn")
            ) {
                Text(s.restore, fontWeight = FontWeight.Bold, color = Color.White)
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    secretInput = ""
                    onDismiss()
                },
                enabled = !isWorking,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(s.cancel, color = c.textMuted)
            }
        }
    )
}
