// Do not change applicationId or signing.
package com.example.ui.screens.settings

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.BackupManager
import com.example.utils.LedgerDateFormatter
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.launch

@Composable
fun LocalBackupSettingsSubScreen(
    authViewModel: AuthViewModel,
    dailyExpenseViewModel: DailyExpenseViewModel?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val coroutineScope = rememberCoroutineScope()
    var preBackupSummary by remember { mutableStateOf<BackupManager.BackupLedgerSummary?>(null) }
    var postRestoreSummary by remember { mutableStateOf<DailyExpenseViewModel.FullBackupRestoreSummary?>(null) }

    val dailyBackupsList by (dailyExpenseViewModel?.dailyBackupsList?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) })
    val lastLocalBackupTime by (dailyExpenseViewModel?.lastLocalBackupTime?.collectAsStateWithLifecycle()
        ?: remember { mutableLongStateOf(0L) })

    LaunchedEffect(Unit) {
        dailyExpenseViewModel?.refreshDailyBackupsList()
    }

    SettingsSubScreenScaffold(
        title = s.localBackupTitle,
        subtitle = s.localBackupSubtitle,
        onBack = onBack
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = c.card),
            border = BorderStroke(1.dp, c.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("local_backup_card")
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
                    Text(
                        text = "7-DAY LOCAL DEVICE BACKUPS",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.greenPrimary,
                        letterSpacing = 0.8.sp
                    )
                    Surface(shape = RoundedCornerShape(50), color = c.greenTint) {
                        Text(
                            text = "EVERY 7 DAYS • MAX ${BackupManager.MAX_LOCAL_BACKUP_COPIES}",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = c.greenPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Text(
                    text = "Automatic on-device JSON snapshots run every 7 days and after changes, keeping up to 7 rolling backup files safely on this device.",
                    fontSize = 12.sp,
                    color = c.textMuted
                )

                val lastLocalFormatted = if (lastLocalBackupTime > 0L) {
                    LedgerDateFormatter.formatRelativeTimestamp(lastLocalBackupTime)
                } else {
                    "Not yet created"
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = c.surfaceSubtle,
                    border = BorderStroke(1.dp, c.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Last Local Snapshot", fontSize = 10.5.sp, color = c.textMuted)
                            Text(
                                text = lastLocalFormatted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.textPrimary,
                                modifier = Modifier.testTag("last_local_backup_date_text")
                            )
                        }
                        TextButton(
                            onClick = {
                                coroutineScope.launch {
                                    preBackupSummary = dailyExpenseViewModel?.getCurrentBackupSummary()
                                        ?: BackupManager.BackupLedgerSummary()
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("local_backup_now_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Backup,
                                contentDescription = null,
                                tint = c.greenPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Backup Now",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.greenPrimary
                            )
                        }
                    }
                }

                if (dailyBackupsList.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.surfaceSubtle,
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = c.textMuted,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "No local backup snapshots found yet. Tap Backup Now above to create your first 7-day device snapshot.",
                                fontSize = 12.sp,
                                color = c.textMuted,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    dailyBackupsList.take(BackupManager.MAX_LOCAL_BACKUP_COPIES).forEach { backup ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = c.surfaceSubtle,
                            border = BorderStroke(1.dp, c.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                ) {
                                    Text(
                                        text = backup.dateDisplay,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = c.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${backup.fileName} • ${backup.fileSizeStr}",
                                        fontSize = 10.5.sp,
                                        color = c.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = {
                                            val vm = dailyExpenseViewModel
                                            if (vm == null) {
                                                Toast.makeText(context, "Restore service unavailable", Toast.LENGTH_SHORT).show()
                                            } else {
                                                vm.restoreBackupFromFile(backup.file, authViewModel) { summary ->
                                                    postRestoreSummary = summary
                                                }
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            text = s.restore,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = c.greenPrimary
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            try {
                                                authViewModel.suppressAutoLockOnce()
                                                val uri = FileProvider.getUriForFile(
                                                    context,
                                                    "${context.packageName}.fileprovider",
                                                    backup.file
                                                )
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/json"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(shareIntent, "Share Local Backup"))
                                            } catch (e: Exception) {
                                                Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Share,
                                            contentDescription = "Share Local Backup",
                                            tint = c.textSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    preBackupSummary?.let { summary ->
        BackupPreSummaryDialog(
            summary = summary,
            onConfirm = {
                preBackupSummary = null
                dailyExpenseViewModel?.triggerManualDailyBackup { ok ->
                    Toast.makeText(
                        context,
                        if (ok) "7-day local backup snapshot saved!" else "Backup failed or empty ledger.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onDismiss = { preBackupSummary = null }
        )
    }

    postRestoreSummary?.let { summary ->
        RestoreSummaryDialog(
            summary = summary,
            onDismiss = { postRestoreSummary = null }
        )
    }
}
