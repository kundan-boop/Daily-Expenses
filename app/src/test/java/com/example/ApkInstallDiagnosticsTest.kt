package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageInstaller
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.diagnostics.ApkInstallDiagnosticsHandler
import com.example.diagnostics.AppTimberLogger
import com.example.diagnostics.FindingSeverity
import com.example.diagnostics.PackageAuditSnapshot
import com.example.diagnostics.SignatureSnapshot
import com.example.ui.screens.settings.HelpFaqScreen
import com.example.ui.theme.DailyExpenseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkInstallDiagnosticsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun baseSnapshot(
        packageName: String = "com.aistudio.dailyexpense.ledger",
        versionName: String = "1.7",
        versionCode: Long = 29932684L,
        minSdk: Int = 24,
        targetSdk: Int = 36,
        sha1: String = ApkInstallDiagnosticsHandler.STANDARD_SIGNING_SHA1,
        sha256: String = ApkInstallDiagnosticsHandler.STANDARD_SIGNING_SHA256,
        declaredPermissions: List<String> = listOf(
            Manifest.permission.INTERNET,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS
        ),
        customPermissions: List<String> = emptyList(),
        providerAuthorities: List<String> = listOf(
            "com.aistudio.dailyexpense.ledger.fileprovider",
            "com.aistudio.dailyexpense.ledger.androidx-startup"
        ),
        apkSizeBytes: Long? = 10_634_647L
    ) = PackageAuditSnapshot(
        packageName = packageName,
        versionName = versionName,
        versionCode = versionCode,
        minSdk = minSdk,
        targetSdk = targetSdk,
        isDebuggable = false,
        installerPackage = "com.android.packageinstaller",
        signature = SignatureSnapshot(
            sha1 = sha1,
            sha256 = sha256,
            subjectDn = "CN=Android Debug, O=Android, C=US",
            signerCount = 1,
            matchesStandardBuildCert = sha256.equals(ApkInstallDiagnosticsHandler.STANDARD_SIGNING_SHA256, ignoreCase = true)
        ),
        declaredPermissions = declaredPermissions,
        customPermissions = customPermissions,
        providerAuthorities = providerAuthorities,
        apkSizeBytes = apkSizeBytes
    )

    @Test
    fun timberLogger_capturesLogsAndPersistsToDiagnosticFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppTimberLogger.init(context)
        AppTimberLogger.clearLogs(context)

        Timber.tag("ApkInstallDiagTest").i("Checking SHA-1 signature continuity")
        Timber.tag("ApkInstallDiagTest").w("Detected sensitive SEND_SMS permission")

        val exported = AppTimberLogger.exportLogsText()
        assertTrue(exported.contains("Checking SHA-1 signature continuity"))
        assertTrue(exported.contains("Detected sensitive SEND_SMS permission"))
        assertTrue(AppTimberLogger.getLogFile(context).exists())
        assertTrue(AppTimberLogger.getLogFile(context).readText().contains("ApkInstallDiagTest"))
    }

    @Test
    fun comparePackages_detectsSignatureMismatchBlocker() {
        val installed = baseSnapshot(
            sha1 = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD",
            sha256 = "11:22:33:44"
        )
        val candidate = baseSnapshot(
            sha1 = ApkInstallDiagnosticsHandler.STANDARD_SIGNING_SHA1,
            sha256 = ApkInstallDiagnosticsHandler.STANDARD_SIGNING_SHA256
        )

        val findings = ApkInstallDiagnosticsHandler.comparePackagesForInstall(
            installed = installed,
            candidate = candidate,
            deviceSdk = 34
        )

        val sigMismatch = findings.firstOrNull { it.id == "sig_mismatch" }
        assertTrue("Expected signature mismatch blocker", sigMismatch != null)
        assertEquals(FindingSeverity.BLOCKER, sigMismatch!!.severity)
        assertTrue(sigMismatch.detail.contains("App not installed"))
    }

    @Test
    fun comparePackages_detectsVersionDowngradeAndProviderAndPermissionConflicts() {
        val installed = baseSnapshot(versionCode = 29932684L)
        val candidate = baseSnapshot(
            versionCode = 8L,
            providerAuthorities = listOf("com.aistudio.dailyexpense.ledger.fileprovider"),
            customPermissions = listOf("com.example.CUSTOM_SYNC_PERM")
        )

        val findings = ApkInstallDiagnosticsHandler.comparePackagesForInstall(
            installed = installed,
            candidate = candidate,
            deviceSdk = 34,
            otherInstalledProviderAuthorities = mapOf(
                "com.aistudio.dailyexpense.ledger.fileprovider" to "com.other.cloned.ledger"
            ),
            otherInstalledCustomPermissions = mapOf(
                "com.example.CUSTOM_SYNC_PERM" to "com.other.cloned.ledger"
            )
        )

        assertTrue(findings.any { it.id == "version_downgrade" && it.severity == FindingSeverity.BLOCKER })
        assertTrue(findings.any { it.id == "provider_authority_conflict" && it.severity == FindingSeverity.BLOCKER })
        assertTrue(findings.any { it.id == "custom_permission_conflict" && it.severity == FindingSeverity.BLOCKER })
    }

    @Test
    fun comparePackages_validUpgradeWithSameCertProducesNoBlockers() {
        val installed = baseSnapshot(versionCode = 8L)
        val candidate = baseSnapshot(versionCode = 29932684L)

        val findings = ApkInstallDiagnosticsHandler.comparePackagesForInstall(
            installed = installed,
            candidate = candidate,
            deviceSdk = 35
        )

        assertFalse(findings.any { it.severity == FindingSeverity.BLOCKER })
        assertTrue(findings.any { it.id == "sig_match" && it.severity == FindingSeverity.PASS })
        assertTrue(findings.any { it.id == "version_ok" && it.severity == FindingSeverity.PASS })
        assertTrue(findings.any { it.id == "apk_size_note" && it.detail.contains("10 MB") })
    }

    @Test
    fun auditInstalledApp_andFormatPackageInstallerFailure_logDiagnostics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppTimberLogger.clearLogs(context)

        val report = ApkInstallDiagnosticsHandler.auditInstalledApp(context)
        assertEquals(context.packageName, report.installedApp?.packageName)
        assertTrue(report.installedApp?.declaredPermissions?.isNotEmpty() == true)

        val sigFailure = ApkInstallDiagnosticsHandler.formatPackageInstallerFailure(
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match"
        )
        assertEquals(FindingSeverity.BLOCKER, sigFailure.severity)
        assertTrue(sigFailure.title.contains("Signature", ignoreCase = true))

        val logs = AppTimberLogger.exportLogsText()
        assertTrue(logs.contains("Starting installed-package audit"))
        assertTrue(logs.contains("PackageInstaller failure recorded"))
    }

    @Test
    fun helpFaqScreen_opensInstallDiagnosticsDialogWithTimberLogs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ApkInstallDiagnosticsHandler.auditInstalledApp(context)

        composeTestRule.setContent {
            DailyExpenseTheme(darkTheme = false) {
                HelpFaqScreen(onBack = {})
            }
        }

        composeTestRule.onNodeWithTag("help_faq_list")
            .performScrollToNode(hasTestTag("help_still_need_card"))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("help_install_diagnostics_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("install_diagnostics_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("install_diag_pick_apk_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("install_diag_copy_logs_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("install_diag_log_output").performScrollTo().assertIsDisplayed()
    }
}
