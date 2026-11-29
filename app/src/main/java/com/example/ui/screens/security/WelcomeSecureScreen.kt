// Do not change applicationId or signing.
package com.example.ui.screens.security

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.security.GoogleDriveCloudClient
import com.example.security.GoogleIdentityManager
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.launch

/**
 * S1: First-launch screen shown ONLY on fresh installs where the database is empty
 * AND onboardingCompleted is not yet set. Existing users updating are never shown this screen.
 */
@Composable
fun WelcomeSecureScreen(
    authViewModel: AuthViewModel,
    dailyExpenseViewModel: DailyExpenseViewModel,
    onCloudBackupsFound: () -> Unit,
    onSetupTwoFactor: () -> Unit,
    onCompletedOrSkipped: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()

    var isSigningIn by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var showSkipWarningDialog by remember { mutableStateOf(false) }
    var showNoBackupsChoiceDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        showSkipWarningDialog = true
    }

    suspend fun afterDriveAuthorizedCheckCloud() {
        val listRes = GoogleDriveCloudClient.listCloudBackups(context)
        isSigningIn = false
        val backups = listRes.getOrNull().orEmpty()
        if (backups.isNotEmpty()) {
            dailyExpenseViewModel.refreshCloudBackups()
            onCloudBackupsFound()
        } else {
            showNoBackupsChoiceDialog = true
        }
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        authViewModel.suppressAutoLockOnce()
        if (res.resultCode == Activity.RESULT_OK) {
            val outcome = GoogleIdentityManager.handleAuthorizationResultIntent(context, res.data)
            if (outcome is GoogleIdentityManager.DriveAuthOutcome.Authorized) {
                coroutineScope.launch { afterDriveAuthorizedCheckCloud() }
            } else {
                isSigningIn = false
                statusError = (outcome as? GoogleIdentityManager.DriveAuthOutcome.Error)?.message
                    ?: "Google Drive permission was not granted."
            }
        } else {
            isSigningIn = false
            statusError = "Google Drive permission is required for encrypted cloud backup."
        }
    }

    fun startGoogleSignInFlow() {
        val act = context.findActivity()
        if (act == null) {
            statusError = "Unable to launch Google Sign-In from this context."
            return
        }
        if (!GoogleIdentityManager.isWebClientIdConfigured()) {
            statusError = "Google Sign-In Web Client ID is not configured in this build. Tap 'Continue without backup' or set GOOGLE_WEB_CLIENT_ID."
            return
        }
        isSigningIn = true
        statusError = null
        coroutineScope.launch {
            when (val signInRes = GoogleIdentityManager.signInWithGoogle(act)) {
                is GoogleIdentityManager.SignInOutcome.Success -> {
                    when (val driveRes = GoogleIdentityManager.authorizeDriveScopes(context)) {
                        is GoogleIdentityManager.DriveAuthOutcome.Authorized -> {
                            afterDriveAuthorizedCheckCloud()
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.ResolutionRequired -> {
                            authViewModel.suppressAutoLockOnce()
                            driveConsentLauncher.launch(
                                IntentSenderRequest.Builder(driveRes.pendingIntentSender.intentSender).build()
                            )
                        }
                        is GoogleIdentityManager.DriveAuthOutcome.Error -> {
                            isSigningIn = false
                            statusError = driveRes.message
                        }
                    }
                }
                is GoogleIdentityManager.SignInOutcome.Cancelled -> {
                    isSigningIn = false
                }
                is GoogleIdentityManager.SignInOutcome.NoAccountFound -> {
                    isSigningIn = false
                    statusError = "No Google account found on this phone. Add a Google account in device Settings or continue without backup."
                }
                is GoogleIdentityManager.SignInOutcome.MissingClientId -> {
                    isSigningIn = false
                    statusError = "Google Sign-In client ID not configured."
                }
                is GoogleIdentityManager.SignInOutcome.Error -> {
                    isSigningIn = false
                    statusError = signInRes.message
                }
            }
        }
    }

    Surface(
        color = c.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("welcome_secure_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(
                            brush = Brush.linearGradient(
                                listOf(c.greenPrimary, c.brandHeaderGradientEnd)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = s.welcomeSecureTitle,
                        tint = Color.White,
                        modifier = Modifier.size(44.dp)
                    )
                }

                Text(
                    text = s.welcomeSecureTitle,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.textPrimary,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = s.welcomeSecureSubtitle,
                    fontSize = 14.sp,
                    color = c.textSecondary,
                    textAlign = TextAlign.Center
                )

                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = c.card),
                    border = BorderStroke(1.dp, c.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        WelcomeFeatureRow(
                            icon = Icons.Default.CloudDone,
                            tint = c.blueAccent,
                            title = "Private Google Drive Sync",
                            desc = "Backups stay in your private Google account app folder — no one else can access them."
                        )
                        WelcomeFeatureRow(
                            icon = Icons.Default.EnhancedEncryption,
                            tint = c.greenPrimary,
                            title = "Two-Factor Recovery",
                            desc = "Encrypted on your device with a passphrase and a 24-character recovery code before upload."
                        )
                        WelcomeFeatureRow(
                            icon = Icons.Default.PhonelinkSetup,
                            tint = c.amberAccent,
                            title = "Full New-Phone Recovery",
                            desc = "Restore customers, transactions, images, profile, store name, and settings if you replace your phone."
                        )
                    }
                }

                if (!statusError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.redTint,
                        border = BorderStroke(1.dp, c.redBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusError!!,
                            fontSize = 12.5.sp,
                            color = c.redDebit,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .padding(top = 24.dp)
            ) {
                Button(
                    onClick = { startGoogleSignInFlow() },
                    enabled = !isSigningIn,
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("welcome_google_signin_btn")
                ) {
                    if (isSigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Connecting Google...", fontWeight = FontWeight.Bold, color = Color.White)
                    } else {
                        Icon(Icons.Default.AccountCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "${s.signInWithGoogle} (Recommended)",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                }

                TextButton(
                    onClick = { showSkipWarningDialog = true },
                    enabled = !isSigningIn,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("welcome_continue_without_backup_btn")
                ) {
                    Text(
                        text = s.continueWithoutBackup,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.textMuted
                    )
                }
            }
        }
    }

    if (showSkipWarningDialog) {
        AlertDialog(
            onDismissRequest = { showSkipWarningDialog = false },
            containerColor = c.card,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(s.skipBackupWarningTitle, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = c.textPrimary)
            },
            text = {
                Text(s.skipBackupWarningBody, fontSize = 13.5.sp, color = c.textSecondary)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSkipWarningDialog = false
                        SecurityVault.setOnboardingCompleted(context, true)
                        onCompletedOrSkipped()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.redDebit),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_skip_backup_btn")
                ) {
                    Text("Continue Without Backup", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showSkipWarningDialog = false },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(s.back, color = c.textSecondary)
                }
            }
        )
    }

    if (showNoBackupsChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showNoBackupsChoiceDialog = false },
            containerColor = c.card,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text("Google Account Connected", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = c.textPrimary)
            },
            text = {
                Text(
                    text = "Signed in as ${googleAccount.maskedEmail}. No previous cloud backup was found. Turn on encrypted backup protection now so future entries stay safe?",
                    fontSize = 13.5.sp,
                    color = c.textSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNoBackupsChoiceDialog = false
                        SecurityVault.setOnboardingCompleted(context, true)
                        onSetupTwoFactor()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Set Passphrase Now", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNoBackupsChoiceDialog = false
                        SecurityVault.setOnboardingCompleted(context, true)
                        Toast.makeText(context, "You can enable encryption anytime in Settings.", Toast.LENGTH_SHORT).show()
                        onCompletedOrSkipped()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Later", color = c.textMuted)
                }
            }
        )
    }
}

@Composable
private fun WelcomeFeatureRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    desc: String
) {
    val c = LedgerTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = tint.copy(alpha = 0.14f),
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = c.textPrimary)
            Text(desc, fontSize = 12.sp, color = c.textSecondary)
        }
    }
}
