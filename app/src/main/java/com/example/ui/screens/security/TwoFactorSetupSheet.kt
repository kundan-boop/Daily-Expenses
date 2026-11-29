// Do not change applicationId or signing.
package com.example.ui.screens.security

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.TextUtils
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TwoFactorSetupMode {
    CREATE_OR_UPDATE,
    ROTATE_RECOVERY_ONLY
}

/**
 * S3: Two-Factor & Encrypted Backup Setup Dialog.
 * Pairs Google Account (Factor 1) with Backup Passphrase/PIN + 24-character Recovery Code (Factor 2).
 */
@Composable
fun TwoFactorSetupSheet(
    mode: TwoFactorSetupMode = TwoFactorSetupMode.CREATE_OR_UPDATE,
    verifiedExistingPassphrase: String? = null,
    authViewModel: AuthViewModel,
    dailyExpenseViewModel: DailyExpenseViewModel?,
    onCompleted: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val userProfile by authViewModel.userProfile.collectAsStateWithLifecycle()
    val alreadyConfigured = remember { SecurityVault.isProtectionConfigured(context) }

    var step by remember {
        mutableIntStateOf(
            if (mode == TwoFactorSetupMode.ROTATE_RECOVERY_ONLY && !verifiedExistingPassphrase.isNullOrBlank()) 2 else 1
        )
    }
    var isNumericPinMode by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var encryptExistingBackups by remember { mutableStateOf(true) }

    var generatedRecoveryCode by remember {
        mutableStateOf(
            if (mode == TwoFactorSetupMode.ROTATE_RECOVERY_ONLY && !verifiedExistingPassphrase.isNullOrBlank()) {
                SecurityVault.rotateRecoveryCode(context, verifiedExistingPassphrase)
                    ?: SecurityVault.generateRecoveryCode()
            } else {
                SecurityVault.generateRecoveryCode()
            }
        )
    }
    var savedCheckboxChecked by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    val validation = remember(passphrase, isNumericPinMode, googleAccount.email, userProfile.phone) {
        if (passphrase.isEmpty()) null
        else SecurityVault.validatePassphraseStrength(
            input = passphrase,
            isNumericPinMode = isNumericPinMode,
            accountEmail = googleAccount.email,
            phone = userProfile.phone
        )
    }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        containerColor = c.card,
        shape = RoundedCornerShape(22.dp),
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving
        ),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .imePadding()
            .padding(horizontal = 14.dp)
            .testTag("two_factor_setup_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.EnhancedEncryption, contentDescription = null, tint = c.greenPrimary)
                Column {
                    Text(
                        text = if (step == 1) s.cloudRecoveryTitle else s.recoveryCodeTitle,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp,
                        color = c.textPrimary
                    )
                    Text(
                        text = if (step == 1) "Step 1 of 2 • Set Backup Passphrase" else "Step 2 of 2 • Save Recovery Code",
                        fontSize = 11.5.sp,
                        color = c.textMuted
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (step == 1) {
                    // Factor 1 summary + Google 2-Step Verification guidance
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceSubtle,
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(18.dp))
                                Text(
                                    text = if (googleAccount.signedIn) {
                                        "Factor 1: Google (${googleAccount.maskedEmail})"
                                    } else {
                                        "Factor 2: Backup Passphrase Encryption"
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )
                            }
                            Text(
                                text = "For full two-factor protection when replacing a lost phone, keep Google 2-Step Verification turned ON on your Google account and set a strong backup passphrase below.",
                                fontSize = 11.5.sp,
                                color = c.textSecondary
                            )
                            TextButton(
                                onClick = {
                                    authViewModel.suppressAutoLockOnce()
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/security"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                modifier = Modifier.heightIn(min = 40.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = c.blueAccent, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Check Google 2-Step Verification", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.blueAccent)
                            }
                        }
                    }

                    // Toggle: Passphrase vs 6-Digit Backup PIN
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !isNumericPinMode,
                            onClick = {
                                isNumericPinMode = false
                                passphrase = ""
                                confirmPassphrase = ""
                                errorMsg = null
                            },
                            label = { Text("Passphrase (8+)", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = isNumericPinMode,
                            onClick = {
                                isNumericPinMode = true
                                passphrase = ""
                                confirmPassphrase = ""
                                errorMsg = null
                            },
                            label = { Text("6-Digit PIN", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { input ->
                            passphrase = if (isNumericPinMode) input.filter { it.isDigit() }.take(12) else input
                            errorMsg = null
                        },
                        label = {
                            Text(if (isNumericPinMode) "New Backup PIN (6+ digits)" else "New Backup Passphrase (8+ chars)")
                        },
                        singleLine = true,
                        visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (isNumericPinMode) KeyboardType.NumberPassword else KeyboardType.Password
                        ),
                        trailingIcon = {
                            IconButton(onClick = { showPassphrase = !showPassphrase }, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    imageVector = if (showPassphrase) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase",
                                    tint = c.textMuted
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("two_factor_passphrase_input")
                    )

                    OutlinedTextField(
                        value = confirmPassphrase,
                        onValueChange = { input ->
                            confirmPassphrase = if (isNumericPinMode) input.filter { it.isDigit() }.take(12) else input
                            errorMsg = null
                        },
                        label = { Text("Confirm ${if (isNumericPinMode) "Backup PIN" else "Passphrase"}") },
                        singleLine = true,
                        visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (isNumericPinMode) KeyboardType.NumberPassword else KeyboardType.Password
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("two_factor_confirm_input")
                    )

                    if (validation != null && !validation.errorMessage.isNullOrBlank()) {
                        Text(validation.errorMessage, fontSize = 12.sp, color = c.redDebit, fontWeight = FontWeight.SemiBold)
                    } else if (validation?.isWeak == true && !validation.warningMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = c.amberTint,
                            border = BorderStroke(1.dp, c.amberBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = c.amberAccent, modifier = Modifier.size(18.dp))
                                Text(validation.warningMessage, fontSize = 11.5.sp, color = c.textPrimary)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { encryptExistingBackups = !encryptExistingBackups }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = encryptExistingBackups,
                            onCheckedChange = { encryptExistingBackups = it }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Also encrypt existing unencrypted local snapshots",
                            fontSize = 12.sp,
                            color = c.textSecondary
                        )
                    }

                    if (!errorMsg.isNullOrBlank()) {
                        Text(errorMsg!!, fontSize = 12.sp, color = c.redDebit, fontWeight = FontWeight.Bold)
                    }
                } else {
                    // Step 2: Recovery Code Display (Copy, Share, Print) + Confirmation Checkbox
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.amberTint,
                        border = BorderStroke(1.dp, c.amberBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = c.amberAccent, modifier = Modifier.size(18.dp))
                            Text(
                                text = s.recoveryCodeWarning,
                                fontSize = 11.5.sp,
                                color = c.textPrimary
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = c.cardElevated,
                        border = BorderStroke(1.5.dp, c.greenPrimary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "RECOVERY CODE (SHOWN ONCE)",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = c.greenPrimary,
                                letterSpacing = 0.8.sp
                            )
                            Text(
                                text = generatedRecoveryCode,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace,
                                color = c.textPrimary,
                                modifier = Modifier.testTag("recovery_code_display_text")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(generatedRecoveryCode))
                                Toast.makeText(context, "Recovery code copied", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("copy_recovery_code_btn")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy recovery code", modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy", fontSize = 11.5.sp, maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = {
                                authViewModel.suppressAutoLockOnce()
                                val shareText = "Daily Expense & Ledger Recovery Code\n" +
                                    (if (googleAccount.maskedEmail.isNotBlank()) "Account: ${googleAccount.maskedEmail}\n" else "") +
                                    "Code: $generatedRecoveryCode\nKeep this offline in a safe place."
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, shareText)
                                }
                                context.startActivity(Intent.createChooser(intent, "Save Recovery Code"))
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("share_recovery_code_btn")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share recovery code", modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share", fontSize = 11.5.sp, maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = {
                                authViewModel.suppressAutoLockOnce()
                                printRecoveryCodeDocument(
                                    context = context,
                                    storeName = userProfile.businessName.ifBlank { s.appName },
                                    maskedEmail = googleAccount.maskedEmail,
                                    recoveryCode = generatedRecoveryCode
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("print_recovery_code_btn")
                        ) {
                            Icon(Icons.Default.Print, contentDescription = "Print recovery code", modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Print", fontSize = 11.5.sp, maxLines = 1)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { savedCheckboxChecked = !savedCheckboxChecked }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = savedCheckboxChecked,
                            onCheckedChange = { savedCheckboxChecked = it },
                            modifier = Modifier.testTag("saved_recovery_code_checkbox")
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "I have saved my recovery code somewhere safe",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.textPrimary
                        )
                    }

                    if (isSaving) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.greenPrimary)
                            Text("Securing backup keys...", fontSize = 12.sp, color = c.textSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (step == 1) {
                Button(
                    onClick = {
                        val check = SecurityVault.validatePassphraseStrength(
                            input = passphrase,
                            isNumericPinMode = isNumericPinMode,
                            accountEmail = googleAccount.email,
                            phone = userProfile.phone
                        )
                        if (!check.isValid) {
                            errorMsg = check.errorMessage
                            return@Button
                        }
                        if (passphrase != confirmPassphrase) {
                            errorMsg = "Entries do not match. Please confirm again."
                            return@Button
                        }
                        generatedRecoveryCode = SecurityVault.generateRecoveryCode()
                        savedCheckboxChecked = false
                        step = 2
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("two_factor_next_btn")
                ) {
                    Text("Continue", fontWeight = FontWeight.Bold, color = Color.White)
                }
            } else {
                Button(
                    onClick = {
                        isSaving = true
                        coroutineScope.launch {
                            if (mode == TwoFactorSetupMode.CREATE_OR_UPDATE) {
                                SecurityVault.configureProtection(
                                    context = context,
                                    passphrase = passphrase,
                                    recoveryCodeFormatted = generatedRecoveryCode,
                                    isNumericPinMode = isNumericPinMode,
                                    preserveExistingMasterDek = alreadyConfigured
                                )
                                if (encryptExistingBackups) {
                                    dailyExpenseViewModel?.encryptExistingLocalBackupsNow { }
                                }
                            }
                            SecurityVault.setOnboardingCompleted(context, true)
                            passphrase = ""
                            confirmPassphrase = ""
                            isSaving = false
                            Toast.makeText(context, "Encrypted backup protection enabled!", Toast.LENGTH_LONG).show()
                            onCompleted()
                        }
                    },
                    enabled = savedCheckboxChecked && !isSaving,
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("two_factor_finish_btn")
                ) {
                    Text("Enable Protection", fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (step == 2 && mode == TwoFactorSetupMode.CREATE_OR_UPDATE) {
                        step = 1
                    } else {
                        passphrase = ""
                        confirmPassphrase = ""
                        onDismiss()
                    }
                },
                enabled = !isSaving,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = if (step == 2 && mode == TwoFactorSetupMode.CREATE_OR_UPDATE) s.back else s.cancel,
                    color = c.textMuted
                )
            }
        }
    )
}

private fun printRecoveryCodeDocument(
    context: Context,
    storeName: String,
    maskedEmail: String,
    recoveryCode: String
) {
    try {
        val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date())
        val safeStore = TextUtils.htmlEncode(storeName)
        val safeEmail = TextUtils.htmlEncode(maskedEmail.ifBlank { "Local Device Backup" })
        val safeCode = TextUtils.htmlEncode(recoveryCode)
        val html = """
            <html>
            <body style="font-family: sans-serif; padding: 32px; color: #111;">
              <h2 style="margin-bottom: 4px;">$safeStore — Emergency Recovery Code</h2>
              <p style="color: #555; font-size: 13px;">Generated on $dateStr • Account: $safeEmail</p>
              <div style="margin: 24px 0; padding: 18px; border: 2px dashed #1B5E20; border-radius: 10px; font-family: monospace; font-size: 20px; font-weight: bold; letter-spacing: 2px; text-align: center;">
                $safeCode
              </div>
              <p style="font-size: 12px; color: #444;">Store this sheet in a safe place offline. You need either your backup passphrase or this recovery code to restore your encrypted backup on a new phone.</p>
            </body>
            </html>
        """.trimIndent()

        val webView = WebView(context)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                if (printManager != null && view != null) {
                    val adapter = view.createPrintDocumentAdapter("Ledger_Recovery_Code")
                    printManager.print(
                        "DailyExpense_Recovery_Code",
                        adapter,
                        PrintAttributes.Builder().build()
                    )
                }
            }
        }
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    } catch (e: Exception) {
        Toast.makeText(context, "Print unavailable: ${e.localizedMessage ?: "Error"}", Toast.LENGTH_SHORT).show()
    }
}
