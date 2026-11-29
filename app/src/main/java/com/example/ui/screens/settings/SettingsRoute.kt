// Do not change applicationId or signing.
package com.example.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.*
import com.example.utils.BackupManager
import com.example.utils.BackupState
import com.example.utils.LocalAppStrings
import java.util.Locale

enum class SettingsRoute(val title: String) {
    Menu("Settings & Account"),
    Profile("Profile"),
    Summary("Financial Summary"),
    SecurityLock("Security & App Lock"),
    ThemeAppearance("Theme & Appearance"),
    Language("Language"),
    Notifications("Notifications & Alerts"),
    GoogleDrive("Google Drive Backups"),
    LocalBackup("Local Backups"),
    ImportExport("Import / Export"),
    Share("Share Application"),
    HelpFaq("Help & FAQ"),
    AppFeatures("App Features"),
    AboutPermissions("About, Permissions & Logout")
}

@Composable
fun SettingsSubScreenScaffold(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    useInternalScroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
    ) {
        Surface(
            shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp),
            color = c.brandHeader,
            shadowElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = s.back,
                        tint = Color.White
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            val baseMod = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
            val bodyMod = if (useInternalScroll) {
                baseMod
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            } else {
                baseMod.fillMaxHeight()
            }
            Column(
                modifier = bodyMod,
                verticalArrangement = if (useInternalScroll) Arrangement.spacedBy(14.dp) else Arrangement.Top,
                content = content
            )
        }
    }
}

@Composable
fun BackupStateStatusBanner(
    state: BackupState,
    successText: String,
    offlineText: String,
    failedText: String,
    inProgressText: String,
    notConfiguredText: String
) {
    val c = LedgerTheme.colors
    val bgColor = when (state) {
        BackupState.SUCCESS -> c.greenTint
        BackupState.PENDING_OFFLINE -> c.amberTint
        BackupState.FAILED -> c.redTint
        BackupState.IN_PROGRESS -> c.blueTint
        BackupState.NOT_CONFIGURED -> c.cardElevated
    }
    val borderColor = when (state) {
        BackupState.SUCCESS -> c.greenBorder
        BackupState.PENDING_OFFLINE -> c.amberBorder
        BackupState.FAILED -> c.redBorder
        BackupState.IN_PROGRESS -> c.blueBorder
        BackupState.NOT_CONFIGURED -> c.border
    }
    val textColor = when (state) {
        BackupState.SUCCESS -> c.greenPrimary
        BackupState.PENDING_OFFLINE -> c.amberAccent
        BackupState.FAILED -> c.redDebit
        BackupState.IN_PROGRESS -> c.blueAccent
        BackupState.NOT_CONFIGURED -> c.textSecondary
    }
    val icon: ImageVector = when (state) {
        BackupState.SUCCESS -> Icons.Default.CheckCircle
        BackupState.PENDING_OFFLINE -> Icons.Default.CloudSync
        BackupState.FAILED -> Icons.Default.ErrorOutline
        BackupState.IN_PROGRESS -> Icons.Default.Sync
        BackupState.NOT_CONFIGURED -> Icons.Default.CloudOff
    }
    val message = when (state) {
        BackupState.SUCCESS -> successText
        BackupState.PENDING_OFFLINE -> offlineText
        BackupState.FAILED -> failedText
        BackupState.IN_PROGRESS -> inProgressText
        BackupState.NOT_CONFIGURED -> notConfiguredText
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun formatSummaryCurrency(amount: Double): String {
    val absVal = kotlin.math.abs(amount)
    val formatted = if (absVal % 1.0 == 0.0) {
        String.format(Locale.US, "₹%,.0f", absVal)
    } else {
        String.format(Locale.US, "₹%,.2f", absVal)
    }
    return if (amount < -0.01) "-$formatted" else formatted
}

@Composable
private fun BackupSummaryMetricRow(
    label: String,
    value: String,
    valueColor: Color = LedgerTheme.colors.textPrimary
) {
    val c = LedgerTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 13.sp, color = c.textSecondary)
        Text(text = value, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = valueColor)
    }
}

@Composable
fun BackupPreSummaryDialog(
    summary: BackupManager.BackupLedgerSummary,
    title: String = "Backup Summary",
    confirmLabel: String = "Create Backup",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val balColor = when {
        summary.totalBalance > 0.01 -> c.greenPrimary
        summary.totalBalance < -0.01 -> c.redDebit
        else -> c.textPrimary
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.card,
        shape = RoundedCornerShape(20.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .padding(horizontal = 20.dp)
            .testTag("backup_pre_summary_dialog"),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Backup, contentDescription = null, tint = c.greenPrimary)
                Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = c.textPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Verify these counts before saving your backup so you can compare after restore:",
                    fontSize = 12.5.sp,
                    color = c.textMuted
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = c.surfaceSubtle,
                    border = BorderStroke(1.dp, c.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BackupSummaryMetricRow("Customers", summary.customerCount.toString())
                        BackupSummaryMetricRow("Transactions", summary.transactionCount.toString())
                        BackupSummaryMetricRow("Images", summary.imageCount.toString())
                        BackupSummaryMetricRow(
                            "Total Balance",
                            formatSummaryCurrency(summary.totalBalance),
                            valueColor = balColor
                        )
                    }
                }
                Text(
                    text = "Includes database, transaction & customer images, profile photo, store name, user name & settings.",
                    fontSize = 11.sp,
                    color = c.textMuted
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_create_backup_button")
            ) {
                Text(confirmLabel, fontWeight = FontWeight.Bold, color = Color.White)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(s.cancel, color = c.textMuted)
            }
        }
    )
}

@Composable
fun RestoreSummaryDialog(
    summary: DailyExpenseViewModel.FullBackupRestoreSummary,
    onDismiss: () -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val balColor = when {
        summary.totalBalance > 0.01 -> c.greenPrimary
        summary.totalBalance < -0.01 -> c.redDebit
        else -> c.textPrimary
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.card,
        shape = RoundedCornerShape(20.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 460.dp)
            .padding(horizontal = 20.dp)
            .testTag("restore_post_summary_dialog"),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (summary.success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = if (summary.success) c.greenPrimary else c.redDebit
                )
                Text(
                    text = if (summary.success) "Restore Summary" else "Restore Failed",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                    color = c.textPrimary
                )
            }
        },
        text = {
            if (!summary.success) {
                Text(
                    text = summary.errorMessage ?: "Invalid backup data",
                    fontSize = 13.sp,
                    color = c.redDebit
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Current ledger totals after restore (compare with your pre-backup summary):",
                        fontSize = 12.5.sp,
                        color = c.textMuted
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceSubtle,
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BackupSummaryMetricRow(
                                "Customers",
                                "${summary.totalCustomers} (+${summary.customersAdded} new)"
                            )
                            BackupSummaryMetricRow(
                                "Transactions",
                                "${summary.totalTransactions} (+${summary.transactionsAdded} new)"
                            )
                            BackupSummaryMetricRow("Images", summary.totalImages.toString())
                            BackupSummaryMetricRow(
                                "Total Balance",
                                formatSummaryCurrency(summary.totalBalance),
                                valueColor = balColor
                            )
                            if (summary.expensesAdded > 0) {
                                BackupSummaryMetricRow("Expenses Added", summary.expensesAdded.toString())
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("restore_summary_done_button")
            ) {
                Text(s.done, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    )
}
