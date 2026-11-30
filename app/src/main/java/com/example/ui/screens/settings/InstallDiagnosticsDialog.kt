package com.example.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.diagnostics.ApkInstallDiagnosticsHandler
import com.example.diagnostics.AppTimberLogger
import com.example.diagnostics.FindingSeverity
import com.example.diagnostics.InstallDiagnosticFinding
import com.example.ui.theme.LedgerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun InstallDiagnosticsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val scope = rememberCoroutineScope()

    val report by ApkInstallDiagnosticsHandler.latestReport.collectAsStateWithLifecycle()
    val timberLogs by AppTimberLogger.logsFlow.collectAsStateWithLifecycle()
    var isInspectingApk by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (report == null) {
            scope.launch(Dispatchers.IO) {
                ApkInstallDiagnosticsHandler.auditInstalledApp(context)
            }
        }
    }

    val pickApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isInspectingApk = true
            scope.launch {
                try {
                    ApkInstallDiagnosticsHandler.inspectCandidateApkUri(context, uri)
                } finally {
                    isInspectingApk = false
                }
            }
        }
    }

    val copiedToast = stringResource(R.string.install_diag_logs_copied)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = c.card,
            border = BorderStroke(1.dp, c.border),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .testTag("install_diagnostics_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = null,
                        tint = c.greenPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.install_diag_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.install_diag_subtitle),
                            fontSize = 11.5.sp,
                            color = c.textMuted
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("install_diag_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close diagnostics",
                            tint = c.textSecondary
                        )
                    }
                }

                HorizontalDivider(color = c.divider)

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val activeReport = report
                    if (activeReport != null) {
                        val hasBlockers = activeReport.hasBlockers
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (hasBlockers) c.redTint else c.greenTint,
                            border = BorderStroke(
                                1.dp,
                                if (hasBlockers) c.redDebit.copy(alpha = 0.4f) else c.greenPrimary.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = activeReport.summaryHeadline,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (hasBlockers) c.redDebit else c.greenPrimary
                                )
                                activeReport.installedApp?.let { inst ->
                                    Text(
                                        text = "Installed: v${inst.versionName} (code ${inst.versionCode}) | SHA-1: ${inst.signature.sha1 ?: "n/a"}",
                                        fontSize = 11.sp,
                                        color = c.textSecondary
                                    )
                                }
                                activeReport.candidateApk?.let { cand ->
                                    Text(
                                        text = "Checked APK: ${cand.packageName} v${cand.versionName} (code ${cand.versionCode}) | SHA-1: ${cand.signature.sha1 ?: "n/a"}",
                                        fontSize = 11.sp,
                                        color = c.textSecondary
                                    )
                                }
                            }
                        }

                        activeReport.findings.forEach { finding ->
                            DiagnosticFindingCard(finding = finding)
                        }
                    }

                    if (isInspectingApk) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = c.greenPrimary
                            )
                            Text(
                                text = stringResource(R.string.install_diag_checking_apk),
                                fontSize = 12.sp,
                                color = c.textSecondary
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.install_diag_timber_logs_header, timberLogs.size),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.textPrimary
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp, max = 180.dp)
                            .background(c.surfaceSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp)
                    ) {
                        val logText = remember(timberLogs) {
                            AppTimberLogger.exportLogsText(maxLines = 80)
                        }
                        Text(
                            text = logText,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            color = c.textSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .testTag("install_diag_log_output")
                        )
                    }
                }

                Button(
                    onClick = {
                        pickApkLauncher.launch(
                            arrayOf(
                                "application/vnd.android.package-archive",
                                "application/octet-stream",
                                "*/*"
                            )
                        )
                    },
                    enabled = !isInspectingApk,
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("install_diag_pick_apk_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.install_diag_check_apk),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val fullReport = ApkInstallDiagnosticsHandler.buildShareableReport(context, report)
                            cm?.setPrimaryClip(ClipData.newPlainText("Timber Install Diagnostics", fullReport))
                            Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.greenPrimary),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("install_diag_copy_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            tint = c.greenPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.install_diag_copy_logs),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.greenPrimary
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                ApkInstallDiagnosticsHandler.auditInstalledApp(context)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("install_diag_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.install_diag_refresh),
                            tint = c.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    TextButton(
                        onClick = { AppTimberLogger.clearLogs(context) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("install_diag_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = stringResource(R.string.install_diag_clear_logs),
                            tint = c.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticFindingCard(finding: InstallDiagnosticFinding) {
    val c = LedgerTheme.colors
    val (tint, icon) = when (finding.severity) {
        FindingSeverity.PASS -> c.greenPrimary to Icons.Default.CheckCircle
        FindingSeverity.WARNING -> c.amberAccent to Icons.Default.WarningAmber
        FindingSeverity.BLOCKER -> c.redDebit to Icons.Default.ErrorOutline
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = c.cardElevated,
        border = BorderStroke(1.dp, c.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = finding.severity.name,
                tint = tint,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${finding.category}: ${finding.title}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = c.textPrimary
                )
                Text(
                    text = finding.detail,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = c.textSecondary
                )
            }
        }
    }
}
