package com.example.diagnostics

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

enum class FindingSeverity {
    PASS,
    WARNING,
    BLOCKER
}

data class InstallDiagnosticFinding(
    val id: String,
    val category: String,
    val severity: FindingSeverity,
    val title: String,
    val detail: String
)

data class SignatureSnapshot(
    val sha1: String?,
    val sha256: String?,
    val subjectDn: String?,
    val signerCount: Int,
    val matchesStandardBuildCert: Boolean
)

data class PackageAuditSnapshot(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val isDebuggable: Boolean,
    val installerPackage: String?,
    val signature: SignatureSnapshot,
    val declaredPermissions: List<String>,
    val customPermissions: List<String>,
    val providerAuthorities: List<String>,
    val apkSizeBytes: Long? = null
)

data class InstallDiagnosticsReport(
    val generatedAtMs: Long,
    val deviceSdk: Int,
    val deviceAbiSummary: String,
    val installedApp: PackageAuditSnapshot?,
    val candidateApk: PackageAuditSnapshot?,
    val findings: List<InstallDiagnosticFinding>,
    val hasBlockers: Boolean,
    val summaryHeadline: String
)

/**
 * Timber-backed pre-install & runtime diagnostics handler focused on identifying:
 *  - APK signing certificate mismatches (INSTALL_FAILED_UPDATE_INCOMPATIBLE)
 *  - VersionCode downgrades (INSTALL_FAILED_VERSION_DOWNGRADE)
 *  - Manifest permission conflicts & sensitive scanner triggers (Play Protect / OEM scan)
 *  - FileProvider / Startup provider authority collisions (INSTALL_FAILED_CONFLICTING_PROVIDER)
 *  - APK structure, 10 MB R8 release minification vs 32 MB debug size, and ZIP alignment issues
 */
object ApkInstallDiagnosticsHandler {

    private const val TAG = "ApkInstallDiag"

    // Shared certificate fingerprint of workspace debug.keystore & CI debug.keystore.base64
    const val STANDARD_SIGNING_SHA1 =
        "80:FE:43:A8:3A:85:D7:F4:AC:FD:A3:94:50:76:41:26:D5:F9:3F:62"
    const val STANDARD_SIGNING_SHA256 =
        "53:AA:7A:7E:E8:AC:B6:34:37:90:1F:56:5B:FF:95:9D:82:65:5A:68:42:A9:12:4A:64:16:E8:1D:8A:DD:1E:08"

    private val SENSITIVE_SCANNER_PERMISSIONS = linkedMapOf(
        Manifest.permission.SEND_SMS to "Background/auto due-reminder SMS permission (often inspected by Play Protect & OEM security scanners).",
        Manifest.permission.READ_CONTACTS to "Contact picker phone-number lookup permission.",
        Manifest.permission.WRITE_EXTERNAL_STORAGE to "Legacy pre-Android 10 (maxSdkVersion=28) storage permission.",
        "android.permission.FOREGROUND_SERVICE" to "Merged from AndroidX WorkManager for background scheduling."
    )

    private val _latestReport = MutableStateFlow<InstallDiagnosticsReport?>(null)
    val latestReport: StateFlow<InstallDiagnosticsReport?> = _latestReport.asStateFlow()

    fun auditInstalledApp(context: Context): InstallDiagnosticsReport {
        AppTimberLogger.init(context)
        val logger = Timber.tag(TAG)
        val appContext = context.applicationContext ?: context
        val pm = appContext.packageManager
        val pkgName = appContext.packageName

        logger.i(
            "Starting installed-package audit | pkg=%s | buildVersion=%s(%d) | device=%s %s | Android=%s(SDK %d) | ABIs=%s",
            pkgName,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            Build.MANUFACTURER,
            Build.MODEL,
            Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT,
            Build.SUPPORTED_ABIS.joinToString(",")
        )

        val installedSnapshot = buildInstalledSnapshot(appContext, pm, pkgName)
        val (otherProviders, otherCustomPerms) = collectOtherPackageCollisions(pm, pkgName)

        val findings = mutableListOf<InstallDiagnosticFinding>()

        if (installedSnapshot == null) {
            logger.e("Failed to load PackageInfo for installed package %s", pkgName)
            findings += InstallDiagnosticFinding(
                id = "installed_pkg_missing",
                category = "Package",
                severity = FindingSeverity.BLOCKER,
                title = "Installed package metadata unavailable",
                detail = "PackageManager could not read metadata for $pkgName."
            )
        } else {
            val sig = installedSnapshot.signature
            logger.i(
                "Installed APK snapshot | version=%s(%d) | minSdk=%d | targetSdk=%d | debuggable=%s | installer=%s | signers=%d | SHA1=%s | SHA256=%s | subject=%s",
                installedSnapshot.versionName,
                installedSnapshot.versionCode,
                installedSnapshot.minSdk,
                installedSnapshot.targetSdk,
                installedSnapshot.isDebuggable,
                installedSnapshot.installerPackage ?: "sideload/unknown",
                sig.signerCount,
                sig.sha1 ?: "unavailable",
                sig.sha256 ?: "unavailable",
                sig.subjectDn ?: "unknown"
            )

            if (sig.sha1 == null || sig.sha256 == null) {
                logger.w("Signing certificate digest unavailable from PackageManager on this runtime.")
                findings += InstallDiagnosticFinding(
                    id = "installed_sig_unavailable",
                    category = "Signature",
                    severity = FindingSeverity.WARNING,
                    title = "Signing certificate unreadable on this runtime",
                    detail = "PackageManager returned no signing certificate bytes."
                )
            } else if (sig.matchesStandardBuildCert) {
                logger.i("Signature matches standard AI Studio & GitHub Actions certificate (SHA-1 %s).", sig.sha1)
                findings += InstallDiagnosticFinding(
                    id = "installed_sig_standard",
                    category = "Signature",
                    severity = FindingSeverity.PASS,
                    title = "Standard shared signing certificate active",
                    detail = "Installed SHA-1 ${sig.sha1}. New APKs built by AI Studio or GitHub Actions (without a custom keystore) match this certificate and update in-place."
                )
            } else {
                logger.w(
                    "Signature differs from standard AI Studio/CI key! Installed SHA-1=%s (expected %s). Updating with a differently signed APK will fail with INSTALL_FAILED_UPDATE_INCOMPATIBLE.",
                    sig.sha1,
                    STANDARD_SIGNING_SHA1
                )
                findings += InstallDiagnosticFinding(
                    id = "installed_sig_custom",
                    category = "Signature",
                    severity = FindingSeverity.WARNING,
                    title = "Different signing certificate detected on device",
                    detail = "Installed app uses SHA-1 ${sig.sha1} instead of ${STANDARD_SIGNING_SHA1}. Any APK signed with a different key will show \"App not installed\" when updating over this install."
                )
            }

            // Provider authority & custom permission collision check against other apps on device
            findings += evaluateProviderAndPermissionCollisions(
                target = installedSnapshot,
                otherInstalledProviderAuthorities = otherProviders,
                otherInstalledCustomPermissions = otherCustomPerms,
                logger = logger
            )

            // Manifest permissions & runtime status audit
            findings += evaluateManifestPermissions(
                context = appContext,
                declaredPermissions = installedSnapshot.declaredPermissions,
                candidatePermissions = null,
                logger = logger
            )

            // Check APK on-disk size if readable
            installedSnapshot.apkSizeBytes?.let { bytes ->
                val mb = String.format(Locale.US, "%.2f", bytes / 1048576.0)
                logger.i("Installed base APK size: %s MiB (%d bytes) | R8 minify/shrink explains ~10 MB release vs ~32 MB debug APKs.", mb, bytes)
            }
        }

        val hasBlockers = findings.any { it.severity == FindingSeverity.BLOCKER }
        val summaryHeadline = when {
            hasBlockers -> "Install conflict detected (${findings.count { it.severity == FindingSeverity.BLOCKER }} blocker(s))"
            findings.any { it.severity == FindingSeverity.WARNING } -> "Audit complete with warnings (check signature/permissions)"
            else -> "Installed package signature & manifest look healthy"
        }

        val report = InstallDiagnosticsReport(
            generatedAtMs = System.currentTimeMillis(),
            deviceSdk = Build.VERSION.SDK_INT,
            deviceAbiSummary = Build.SUPPORTED_ABIS.joinToString(", "),
            installedApp = installedSnapshot,
            candidateApk = null,
            findings = findings,
            hasBlockers = hasBlockers,
            summaryHeadline = summaryHeadline
        )
        _latestReport.value = report
        logger.i("Installed-package audit finished: %s", summaryHeadline)
        return report
    }

    suspend fun inspectCandidateApkUri(context: Context, uri: Uri): InstallDiagnosticsReport =
        withContext(Dispatchers.IO) {
            AppTimberLogger.init(context)
            val logger = Timber.tag(TAG)
            val appContext = context.applicationContext ?: context
            val pm = appContext.packageManager
            val pkgName = appContext.packageName

            logger.i("Inspecting candidate APK from Uri: %s", uri.toString())

            val installedSnapshot = buildInstalledSnapshot(appContext, pm, pkgName)
            val (otherProviders, otherCustomPerms) = collectOtherPackageCollisions(pm, pkgName)

            val inspectDir = File(appContext.cacheDir, "apk_inspect").apply {
                if (!exists()) mkdirs()
            }
            val tempApk = File(inspectDir, "candidate_${System.currentTimeMillis()}.apk")

            try {
                val copiedBytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                    tempApk.outputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: throw IllegalStateException("Could not open selected APK file stream.")

                logger.i("Copied candidate APK to temp file (%d bytes).", copiedBytes)

                val zipIssues = inspectApkZipStructure(tempApk, logger)
                val candidateSnapshot = buildArchiveSnapshot(pm, tempApk, copiedBytes, logger)

                if (candidateSnapshot == null) {
                    logger.e("PackageManager.getPackageArchiveInfo returned null for %s (corrupt or invalid APK).", tempApk.name)
                    val failureFindings = listOf(
                        InstallDiagnosticFinding(
                            id = "archive_parse_failed",
                            category = "APK Structure",
                            severity = FindingSeverity.BLOCKER,
                            title = "APK archive could not be parsed",
                            detail = "Android failed to read package metadata from this file (corrupted download, incomplete ZIP extraction, or non-APK file). Re-download and verify the file ends in .apk."
                        )
                    ) + zipIssues.mapIndexed { idx, issue ->
                        InstallDiagnosticFinding(
                            id = "zip_issue_$idx",
                            category = "APK Structure",
                            severity = FindingSeverity.BLOCKER,
                            title = "APK structure issue",
                            detail = issue
                        )
                    }
                    val failReport = InstallDiagnosticsReport(
                        generatedAtMs = System.currentTimeMillis(),
                        deviceSdk = Build.VERSION.SDK_INT,
                        deviceAbiSummary = Build.SUPPORTED_ABIS.joinToString(", "),
                        installedApp = installedSnapshot,
                        candidateApk = null,
                        findings = failureFindings,
                        hasBlockers = true,
                        summaryHeadline = "Invalid or unreadable APK file"
                    )
                    _latestReport.value = failReport
                    return@withContext failReport
                }

                val findings = comparePackagesForInstall(
                    installed = installedSnapshot,
                    candidate = candidateSnapshot,
                    deviceSdk = Build.VERSION.SDK_INT,
                    otherInstalledProviderAuthorities = otherProviders,
                    otherInstalledCustomPermissions = otherCustomPerms,
                    zipIssues = zipIssues
                ) + evaluateManifestPermissions(
                    context = appContext,
                    declaredPermissions = installedSnapshot?.declaredPermissions.orEmpty(),
                    candidatePermissions = candidateSnapshot.declaredPermissions,
                    logger = logger
                )

                val hasBlockers = findings.any { it.severity == FindingSeverity.BLOCKER }
                val headline = when {
                    hasBlockers -> "Cannot install cleanly: ${findings.first { it.severity == FindingSeverity.BLOCKER }.title}"
                    findings.any { it.severity == FindingSeverity.WARNING } -> "Compatible with warnings — tap Install & allow scanner if prompted"
                    else -> "Candidate APK matches signature & manifest — ready to update"
                }

                logger.i("Candidate APK verdict: %s", headline)
                val report = InstallDiagnosticsReport(
                    generatedAtMs = System.currentTimeMillis(),
                    deviceSdk = Build.VERSION.SDK_INT,
                    deviceAbiSummary = Build.SUPPORTED_ABIS.joinToString(", "),
                    installedApp = installedSnapshot,
                    candidateApk = candidateSnapshot,
                    findings = findings,
                    hasBlockers = hasBlockers,
                    summaryHeadline = headline
                )
                _latestReport.value = report
                report
            } catch (e: Exception) {
                logger.e(e, "Failed while inspecting candidate APK Uri")
                val errReport = InstallDiagnosticsReport(
                    generatedAtMs = System.currentTimeMillis(),
                    deviceSdk = Build.VERSION.SDK_INT,
                    deviceAbiSummary = Build.SUPPORTED_ABIS.joinToString(", "),
                    installedApp = installedSnapshot,
                    candidateApk = null,
                    findings = listOf(
                        InstallDiagnosticFinding(
                            id = "apk_read_error",
                            category = "APK Structure",
                            severity = FindingSeverity.BLOCKER,
                            title = "Could not inspect APK file",
                            detail = e.message ?: e.javaClass.simpleName
                        )
                    ),
                    hasBlockers = true,
                    summaryHeadline = "APK inspection failed: ${e.message ?: "unknown error"}"
                )
                _latestReport.value = errReport
                errReport
            } finally {
                runCatching { if (tempApk.exists()) tempApk.delete() }
            }
        }

    fun comparePackagesForInstall(
        installed: PackageAuditSnapshot?,
        candidate: PackageAuditSnapshot,
        deviceSdk: Int,
        otherInstalledProviderAuthorities: Map<String, String> = emptyMap(),
        otherInstalledCustomPermissions: Map<String, String> = emptyMap(),
        zipIssues: List<String> = emptyList()
    ): List<InstallDiagnosticFinding> {
        val logger = Timber.tag(TAG)
        val findings = mutableListOf<InstallDiagnosticFinding>()

        // 1. Package ID check
        if (installed != null && candidate.packageName != installed.packageName) {
            logger.e(
                "BLOCKER: Package ID mismatch | installed=%s | candidate=%s",
                installed.packageName,
                candidate.packageName
            )
            findings += InstallDiagnosticFinding(
                id = "pkg_mismatch",
                category = "Package",
                severity = FindingSeverity.BLOCKER,
                title = "Different applicationId (${candidate.packageName})",
                detail = "Installed package is ${installed.packageName}, whereas this APK uses ${candidate.packageName}. It cannot update the existing app."
            )
        } else {
            logger.i("Package ID matches: %s", candidate.packageName)
            findings += InstallDiagnosticFinding(
                id = "pkg_match",
                category = "Package",
                severity = FindingSeverity.PASS,
                title = "Package ID matches (${candidate.packageName})",
                detail = "Both builds use the exact package identifier ${candidate.packageName}."
            )
        }

        // 2. Signature comparison (INSTALL_FAILED_UPDATE_INCOMPATIBLE)
        if (installed != null) {
            val instSig = installed.signature
            val candSig = candidate.signature
            when {
                instSig.sha256.isNullOrBlank() || candSig.sha256.isNullOrBlank() -> {
                    logger.w(
                        "Signature comparison incomplete | installedSha256=%s | candidateSha256=%s",
                        instSig.sha256 ?: "missing",
                        candSig.sha256 ?: "missing"
                    )
                    findings += InstallDiagnosticFinding(
                        id = "sig_incomplete",
                        category = "Signature",
                        severity = FindingSeverity.WARNING,
                        title = "Could not verify candidate APK certificate",
                        detail = "Installed SHA-1=${instSig.sha1 ?: "unknown"}, Candidate SHA-1=${candSig.sha1 ?: "unreadable"}. If Android rejects install, the signing keys may differ."
                    )
                }
                !instSig.sha256.equals(candSig.sha256, ignoreCase = true) -> {
                    logger.e(
                        "BLOCKER [INSTALL_FAILED_UPDATE_INCOMPATIBLE]: Signing certificate mismatch! Installed SHA-1=%s (%s) vs Candidate APK SHA-1=%s (%s)",
                        instSig.sha1,
                        instSig.sha256,
                        candSig.sha1,
                        candSig.sha256
                    )
                    findings += InstallDiagnosticFinding(
                        id = "sig_mismatch",
                        category = "Signature",
                        severity = FindingSeverity.BLOCKER,
                        title = "Signing signature mismatch (INSTALL_FAILED_UPDATE_INCOMPATIBLE)",
                        detail = "Phone app SHA-1: ${instSig.sha1}\nAPK SHA-1: ${candSig.sha1}\nAndroid blocks updating an app with a different certificate and shows \"App not installed\". Make a Local/Google Drive backup, uninstall once, install this APK, then restore your backup—or sign future builds with the original keystore."
                    )
                }
                else -> {
                    logger.i("Signature matches installed app cleanly (SHA-1 %s).", candSig.sha1)
                    findings += InstallDiagnosticFinding(
                        id = "sig_match",
                        category = "Signature",
                        severity = FindingSeverity.PASS,
                        title = "Signing certificate matches installed app",
                        detail = "SHA-1 ${candSig.sha1} matches the currently installed app."
                    )
                }
            }
        }

        // 3. VersionCode check (INSTALL_FAILED_VERSION_DOWNGRADE)
        if (installed != null) {
            if (candidate.versionCode < installed.versionCode) {
                logger.e(
                    "BLOCKER [INSTALL_FAILED_VERSION_DOWNGRADE]: Candidate versionCode=%d < Installed versionCode=%d",
                    candidate.versionCode,
                    installed.versionCode
                )
                findings += InstallDiagnosticFinding(
                    id = "version_downgrade",
                    category = "Version",
                    severity = FindingSeverity.BLOCKER,
                    title = "Version code downgrade (${candidate.versionCode} < ${installed.versionCode})",
                    detail = "Android blocks installing an older versionCode (${candidate.versionCode}) over a newer installed version (${installed.versionCode}) (INSTALL_FAILED_VERSION_DOWNGRADE). Build with a higher versionCode (CI builds use monotonic epoch minutes)."
                )
            } else {
                logger.i(
                    "Version code check passed | installed=%s(%d) -> candidate=%s(%d)",
                    installed.versionName,
                    installed.versionCode,
                    candidate.versionName,
                    candidate.versionCode
                )
                findings += InstallDiagnosticFinding(
                    id = "version_ok",
                    category = "Version",
                    severity = FindingSeverity.PASS,
                    title = "Version code valid (${installed.versionCode} -> ${candidate.versionCode})",
                    detail = "Candidate ${candidate.versionName} (${candidate.versionCode}) can upgrade installed ${installed.versionName} (${installed.versionCode})."
                )
            }
        }

        // 4. Min SDK check
        if (deviceSdk < candidate.minSdk) {
            logger.e(
                "BLOCKER [INSTALL_FAILED_OLDER_SDK]: Device SDK %d < Candidate minSdk %d",
                deviceSdk,
                candidate.minSdk
            )
            findings += InstallDiagnosticFinding(
                id = "min_sdk_blocker",
                category = "Compatibility",
                severity = FindingSeverity.BLOCKER,
                title = "Device Android version too old (SDK $deviceSdk < ${candidate.minSdk})",
                detail = "This APK requires Android API ${candidate.minSdk}+."
            )
        } else {
            findings += InstallDiagnosticFinding(
                id = "min_sdk_ok",
                category = "Compatibility",
                severity = FindingSeverity.PASS,
                title = "Android SDK compatible (Device API $deviceSdk >= minSdk ${candidate.minSdk})",
                detail = "Target SDK is ${candidate.targetSdk}."
            )
        }

        // 5. Provider authority & custom permission conflicts against other installed apps
        findings += evaluateProviderAndPermissionCollisions(
            target = candidate,
            otherInstalledProviderAuthorities = otherInstalledProviderAuthorities,
            otherInstalledCustomPermissions = otherInstalledCustomPermissions,
            logger = logger
        )

        // 6. ZIP / resources.arsc / .so alignment check
        if (zipIssues.isNotEmpty()) {
            zipIssues.forEachIndexed { idx, issue ->
                logger.e("BLOCKER [APK_STRUCTURE]: %s", issue)
                findings += InstallDiagnosticFinding(
                    id = "zip_issue_$idx",
                    category = "APK Structure",
                    severity = FindingSeverity.BLOCKER,
                    title = "APK structure/alignment issue",
                    detail = issue
                )
            }
        } else if (candidate.apkSizeBytes != null) {
            val mb = String.format(Locale.US, "%.2f", candidate.apkSizeBytes / 1048576.0)
            logger.i("Candidate APK ZIP structure valid | size=%s MiB (%d bytes)", mb, candidate.apkSizeBytes)
            findings += InstallDiagnosticFinding(
                id = "apk_size_note",
                category = "APK Structure",
                severity = FindingSeverity.PASS,
                title = "Valid APK packaging ($mb MiB)",
                detail = "Release APKs are ~10 MB because R8 code minification & resource shrinking strip unused Material icons and debug code—all features remain intact."
            )
        }

        return findings
    }

    fun formatPackageInstallerFailure(status: Int, statusMessage: String?): InstallDiagnosticFinding {
        val logger = Timber.tag(TAG)
        val raw = statusMessage?.trim().orEmpty()
        val combined = "$status $raw".uppercase(Locale.US)

        val finding = when {
            combined.contains("UPDATE_INCOMPATIBLE") ||
                combined.contains("SIGNATURE") ||
                status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                InstallDiagnosticFinding(
                    id = "pi_signature_conflict",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Signature or compatibility conflict",
                    detail = "Android PackageInstaller rejected the APK (${raw.ifBlank { "STATUS_FAILURE_INCOMPATIBLE" }}). The existing app on the device has a different signing certificate. Back up data first, uninstall once, install the new APK, and restore."
                )
            }
            combined.contains("VERSION_DOWNGRADE") -> {
                InstallDiagnosticFinding(
                    id = "pi_version_downgrade",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Version downgrade rejected",
                    detail = "Installed versionCode is higher than the APK being installed (${raw.ifBlank { "INSTALL_FAILED_VERSION_DOWNGRADE" }})."
                )
            }
            combined.contains("CONFLICTING_PROVIDER") ||
                combined.contains("DUPLICATE_PERMISSION") ||
                status == PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                InstallDiagnosticFinding(
                    id = "pi_conflict",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Provider or permission conflict",
                    detail = "Another app or existing installation owns a conflicting authority/permission (${raw.ifBlank { "STATUS_FAILURE_CONFLICT" }})."
                )
            }
            status == PackageInstaller.STATUS_FAILURE_BLOCKED -> {
                InstallDiagnosticFinding(
                    id = "pi_blocked",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Installation blocked by Play Protect / device policy",
                    detail = raw.ifBlank { "Device security scanner or unknown-sources restriction blocked installation." }
                )
            }
            status == PackageInstaller.STATUS_FAILURE_STORAGE -> {
                InstallDiagnosticFinding(
                    id = "pi_storage",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Insufficient device storage",
                    detail = raw.ifBlank { "Free up storage space on your phone and try again." }
                )
            }
            status == PackageInstaller.STATUS_FAILURE_INVALID -> {
                InstallDiagnosticFinding(
                    id = "pi_invalid",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Invalid or corrupted APK package",
                    detail = raw.ifBlank { "PackageParser could not parse this APK." }
                )
            }
            status == PackageInstaller.STATUS_FAILURE_ABORTED -> {
                InstallDiagnosticFinding(
                    id = "pi_aborted",
                    category = "PackageInstaller",
                    severity = FindingSeverity.WARNING,
                    title = "Installation cancelled",
                    detail = raw.ifBlank { "The install prompt was cancelled before completion." }
                )
            }
            else -> {
                InstallDiagnosticFinding(
                    id = "pi_unknown",
                    category = "PackageInstaller",
                    severity = FindingSeverity.BLOCKER,
                    title = "Installation failed (code $status)",
                    detail = raw.ifBlank { "Unknown PackageInstaller error." }
                )
            }
        }

        logger.e("PackageInstaller failure recorded | status=%d | raw=%s | diagnosis=%s", status, raw, finding.title)
        return finding
    }

    fun buildShareableReport(context: Context, report: InstallDiagnosticsReport?): String {
        val effectiveReport = report ?: auditInstalledApp(context)
        val sb = StringBuilder()
        sb.appendLine("=== Daily Expense & Ledger — Install & Timber Diagnostics ===")
        sb.appendLine("Device Android SDK: ${effectiveReport.deviceSdk} | ABIs: ${effectiveReport.deviceAbiSummary}")
        sb.appendLine("Verdict: ${effectiveReport.summaryHeadline}")
        sb.appendLine()

        effectiveReport.installedApp?.let { app ->
            sb.appendLine("[Installed App]")
            sb.appendLine("Package: ${app.packageName}")
            sb.appendLine("Version: ${app.versionName} (versionCode=${app.versionCode})")
            sb.appendLine("SDKs: minSdk=${app.minSdk}, targetSdk=${app.targetSdk}, debuggable=${app.isDebuggable}")
            sb.appendLine("Installer: ${app.installerPackage ?: "sideload/unknown"}")
            sb.appendLine("Cert SHA-1: ${app.signature.sha1 ?: "unavailable"}")
            sb.appendLine("Cert SHA-256: ${app.signature.sha256 ?: "unavailable"}")
            sb.appendLine("Cert Subject: ${app.signature.subjectDn ?: "unknown"}")
            sb.appendLine("Providers: ${app.providerAuthorities.joinToString(", ").ifBlank { "none" }}")
            sb.appendLine("Permissions (${app.declaredPermissions.size}): ${app.declaredPermissions.joinToString(", ")}")
            sb.appendLine()
        }

        effectiveReport.candidateApk?.let { cand ->
            sb.appendLine("[Selected Candidate APK]")
            sb.appendLine("Package: ${cand.packageName}")
            sb.appendLine("Version: ${cand.versionName} (versionCode=${cand.versionCode})")
            sb.appendLine("Size: ${cand.apkSizeBytes ?: -1} bytes")
            sb.appendLine("SDKs: minSdk=${cand.minSdk}, targetSdk=${cand.targetSdk}, debuggable=${cand.isDebuggable}")
            sb.appendLine("Cert SHA-1: ${cand.signature.sha1 ?: "unavailable"}")
            sb.appendLine("Cert SHA-256: ${cand.signature.sha256 ?: "unavailable"}")
            sb.appendLine("Providers: ${cand.providerAuthorities.joinToString(", ").ifBlank { "none" }}")
            sb.appendLine("Permissions (${cand.declaredPermissions.size}): ${cand.declaredPermissions.joinToString(", ")}")
            sb.appendLine()
        }

        sb.appendLine("[Diagnostic Checks]")
        effectiveReport.findings.forEach { finding ->
            sb.appendLine("- [${finding.severity.name}] (${finding.category}) ${finding.title}: ${finding.detail}")
        }
        sb.appendLine()
        sb.appendLine("[Timber Log Tail]")
        sb.appendLine(AppTimberLogger.exportLogsText(maxLines = 150))
        return sb.toString()
    }

    private fun evaluateProviderAndPermissionCollisions(
        target: PackageAuditSnapshot,
        otherInstalledProviderAuthorities: Map<String, String>,
        otherInstalledCustomPermissions: Map<String, String>,
        logger: Timber.Tree
    ): List<InstallDiagnosticFinding> {
        val results = mutableListOf<InstallDiagnosticFinding>()
        val conflictingAuthorities = target.providerAuthorities.mapNotNull { authority ->
            otherInstalledProviderAuthorities[authority]?.let { ownerPkg -> authority to ownerPkg }
        }
        if (conflictingAuthorities.isNotEmpty()) {
            conflictingAuthorities.forEach { (auth, owner) ->
                logger.e(
                    "BLOCKER [INSTALL_FAILED_CONFLICTING_PROVIDER]: Authority '%s' already claimed by package '%s'",
                    auth,
                    owner
                )
            }
            val summary = conflictingAuthorities.joinToString("; ") { "${it.first} (owned by ${it.second})" }
            results += InstallDiagnosticFinding(
                id = "provider_authority_conflict",
                category = "Manifest Providers",
                severity = FindingSeverity.BLOCKER,
                title = "Provider authority conflict detected",
                detail = "Conflicting authorities: $summary. Android blocks installation with INSTALL_FAILED_CONFLICTING_PROVIDER."
            )
        } else {
            logger.i("Manifest provider authorities clear (%d authorities, 0 collisions).", target.providerAuthorities.size)
            results += InstallDiagnosticFinding(
                id = "provider_authority_ok",
                category = "Manifest Providers",
                severity = FindingSeverity.PASS,
                title = "No provider authority conflicts",
                detail = "Authorities (${target.providerAuthorities.joinToString(", ").ifBlank { "none" }}) do not collide with any other installed package."
            )
        }

        val conflictingCustomPerms = target.customPermissions.mapNotNull { perm ->
            otherInstalledCustomPermissions[perm]?.let { ownerPkg -> perm to ownerPkg }
        }
        if (conflictingCustomPerms.isNotEmpty()) {
            conflictingCustomPerms.forEach { (perm, owner) ->
                logger.e(
                    "BLOCKER [INSTALL_FAILED_DUPLICATE_PERMISSION]: Custom permission '%s' already owned by '%s'",
                    perm,
                    owner
                )
            }
            val summary = conflictingCustomPerms.joinToString("; ") { "${it.first} (owned by ${it.second})" }
            results += InstallDiagnosticFinding(
                id = "custom_permission_conflict",
                category = "Manifest Permissions",
                severity = FindingSeverity.BLOCKER,
                title = "Duplicate custom permission conflict",
                detail = "Conflicting permissions: $summary (INSTALL_FAILED_DUPLICATE_PERMISSION)."
            )
        }

        return results
    }

    private fun evaluateManifestPermissions(
        context: Context,
        declaredPermissions: List<String>,
        candidatePermissions: List<String>?,
        logger: Timber.Tree
    ): List<InstallDiagnosticFinding> {
        val permissionsToInspect = (candidatePermissions ?: declaredPermissions).distinct()
        val runtimePermissionsToCheck = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.SEND_SMS)
        }
        val runtimeSummary = runtimePermissionsToCheck.joinToString(", ") { perm ->
            val shortName = perm.substringAfterLast('.')
            val granted = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            "$shortName=${if (granted) "GRANTED" else "DENIED"}"
        }

        logger.i("Declared manifest permissions (%d): %s", permissionsToInspect.size, permissionsToInspect.joinToString(", "))
        logger.i("Runtime permission grant state: %s", runtimeSummary)

        val sensitivePresent = permissionsToInspect.filter { SENSITIVE_SCANNER_PERMISSIONS.containsKey(it) }
        val newlyAdded = if (candidatePermissions != null) {
            candidatePermissions.filter { it !in declaredPermissions }
        } else {
            emptyList()
        }

        if (newlyAdded.isNotEmpty()) {
            logger.w("Candidate APK adds new manifest permissions vs installed app: %s", newlyAdded.joinToString(", "))
        }

        val detailBuilder = StringBuilder()
        detailBuilder.append("Declared (${permissionsToInspect.size}): ${permissionsToInspect.joinToString(", ") { it.substringAfterLast('.') }}.")
        if (sensitivePresent.isNotEmpty()) {
            detailBuilder.append("\nScanner-flagged permissions: ${sensitivePresent.joinToString(", ") { it.substringAfterLast('.') }} (trigger pre-install Play Protect / OEM scan, not a signature blocker by themselves).")
        }
        if (newlyAdded.isNotEmpty()) {
            detailBuilder.append("\nAdded in candidate APK: ${newlyAdded.joinToString(", ")}.")
        }
        detailBuilder.append("\nRuntime grants: $runtimeSummary.")

        return listOf(
            InstallDiagnosticFinding(
                id = "manifest_permissions_audit",
                category = "Manifest Permissions",
                severity = if (newlyAdded.isNotEmpty() || sensitivePresent.isNotEmpty()) FindingSeverity.WARNING else FindingSeverity.PASS,
                title = "Manifest permissions audited (${permissionsToInspect.size} declared)",
                detail = detailBuilder.toString()
            )
        )
    }

    private fun buildInstalledSnapshot(
        context: Context,
        pm: PackageManager,
        pkgName: String
    ): PackageAuditSnapshot? {
        return runCatching {
            val baseInfo = getPackageInfoCompat(
                pm,
                pkgName,
                PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS
            ) ?: return null

            val sigFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val sigInfo = runCatching { getPackageInfoCompat(pm, pkgName, sigFlags) }.getOrNull() ?: baseInfo
            val signature = extractSignatureSnapshot(sigInfo)

            val apkSize = baseInfo.applicationInfo?.publicSourceDir?.let { path ->
                runCatching { File(path).takeIf { it.exists() }?.length() }.getOrNull()
            }

            val installer = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    pm.getInstallSourceInfo(pkgName).installingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstallerPackageName(pkgName)
                }
            }.getOrNull()

            toSnapshot(
                pkgInfo = baseInfo,
                signature = signature,
                installerPackage = installer,
                apkSizeBytes = apkSize
            )
        }.onFailure { err ->
            Timber.tag(TAG).e(err, "Error building installed package snapshot")
        }.getOrNull()
    }

    private fun buildArchiveSnapshot(
        pm: PackageManager,
        apkFile: File,
        apkSizeBytes: Long,
        logger: Timber.Tree
    ): PackageAuditSnapshot? {
        val baseFlags = PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS
        val sigFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        val info = getPackageArchiveInfoCompat(pm, apkFile.absolutePath, baseFlags or sigFlags)
            ?: getPackageArchiveInfoCompat(pm, apkFile.absolutePath, baseFlags)
            ?: return null

        info.applicationInfo?.let { ai ->
            ai.sourceDir = apkFile.absolutePath
            ai.publicSourceDir = apkFile.absolutePath
        }

        var signature = extractSignatureSnapshot(info)
        if (signature.sha256 == null) {
            // Fallback to reading PKCS7 cert from META-INF if PackageManager didn't populate archive signatures
            val certFromZip = extractCertificateFromApkZip(apkFile, logger)
            if (certFromZip != null) {
                signature = certFromZip
            }
        }

        return toSnapshot(
            pkgInfo = info,
            signature = signature,
            installerPackage = null,
            apkSizeBytes = apkSizeBytes
        )
    }

    private fun toSnapshot(
        pkgInfo: PackageInfo,
        signature: SignatureSnapshot,
        installerPackage: String?,
        apkSizeBytes: Long?
    ): PackageAuditSnapshot {
        val appInfo = pkgInfo.applicationInfo
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        val minSdk = appInfo?.minSdkVersion ?: 1
        val targetSdk = appInfo?.targetSdkVersion ?: 0
        val isDebuggable = ((appInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val declaredPerms = pkgInfo.requestedPermissions?.toList().orEmpty()
        val customPerms = pkgInfo.permissions?.mapNotNull { it.name }.orEmpty()
        val authorities = pkgInfo.providers
            ?.flatMap { provider ->
                provider.authority?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            }
            ?.distinct()
            .orEmpty()

        return PackageAuditSnapshot(
            packageName = pkgInfo.packageName.orEmpty(),
            versionName = pkgInfo.versionName ?: "unknown",
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            isDebuggable = isDebuggable,
            installerPackage = installerPackage,
            signature = signature,
            declaredPermissions = declaredPerms,
            customPermissions = customPerms,
            providerAuthorities = authorities,
            apkSizeBytes = apkSizeBytes
        )
    }

    private fun collectOtherPackageCollisions(
        pm: PackageManager,
        selfPackageName: String
    ): Pair<Map<String, String>, Map<String, String>> {
        val authoritiesMap = mutableMapOf<String, String>()
        val customPermsMap = mutableMapOf<String, String>()

        runCatching {
            val packages = getInstalledPackagesCompat(
                pm,
                PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS
            )
            for (pkg in packages) {
                val otherName = pkg.packageName ?: continue
                if (otherName == selfPackageName) continue

                pkg.providers?.forEach { provider ->
                    provider.authority?.split(';')?.forEach { auth ->
                        val trimmed = auth.trim()
                        if (trimmed.isNotEmpty()) {
                            authoritiesMap[trimmed] = otherName
                        }
                    }
                }
                pkg.permissions?.forEach { perm ->
                    val permName = perm.name?.trim()
                    if (!permName.isNullOrEmpty()) {
                        customPermsMap[permName] = otherName
                    }
                }
            }
        }.onFailure { err ->
            Timber.tag(TAG).w("Limited package visibility while scanning provider/permission collisions: %s", err.message)
        }

        return authoritiesMap to customPermsMap
    }

    private fun inspectApkZipStructure(apkFile: File, logger: Timber.Tree): List<String> {
        val issues = mutableListOf<String>()
        runCatching {
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries().toList()
                val byName = entries.associateBy { it.name }

                if (!byName.containsKey("AndroidManifest.xml")) {
                    issues += "Missing AndroidManifest.xml inside APK."
                }
                val dexCount = entries.count { it.name.startsWith("classes") && it.name.endsWith(".dex") }
                if (dexCount == 0) {
                    issues += "Missing classes.dex inside APK."
                }
                val arscEntry = byName["resources.arsc"]
                if (arscEntry == null) {
                    issues += "Missing resources.arsc inside APK."
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && arscEntry.method != ZipEntry.STORED) {
                    issues += "resources.arsc is compressed (method=${arscEntry.method}); Android 11+ requires Stored (uncompressed) resources.arsc."
                }

                val compressedSo = entries.filter {
                    it.name.startsWith("lib/") && it.name.endsWith(".so") && it.method != ZipEntry.STORED
                }
                if (compressedSo.isNotEmpty()) {
                    logger.w("Native libs stored compressed (%d entries); verify extractNativeLibs attribute.", compressedSo.size)
                }

                logger.d(
                    "APK ZIP audit | entries=%d | dexCount=%d | resources.arsc=%s",
                    entries.size,
                    dexCount,
                    if (arscEntry?.method == ZipEntry.STORED) "STORED" else "COMPRESSED"
                )
            }
        }.onFailure { err ->
            issues += "APK ZIP archive cannot be opened (${err.message ?: err.javaClass.simpleName})."
        }
        return issues
    }

    private fun extractSignatureSnapshot(pkgInfo: PackageInfo): SignatureSnapshot {
        val rawSignatures: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            when {
                signingInfo == null -> {
                    @Suppress("DEPRECATION")
                    pkgInfo.signatures?.toList().orEmpty()
                }
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners?.toList().orEmpty()
                else -> signingInfo.signingCertificateHistory?.toList().orEmpty()
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.toList().orEmpty()
        }

        val firstBytes = rawSignatures.firstOrNull()?.toByteArray()
            ?: return SignatureSnapshot(
                sha1 = null,
                sha256 = null,
                subjectDn = null,
                signerCount = 0,
                matchesStandardBuildCert = false
            )

        return snapshotFromCertBytes(firstBytes, rawSignatures.size)
    }

    private fun extractCertificateFromApkZip(apkFile: File, logger: Timber.Tree): SignatureSnapshot? {
        return runCatching {
            ZipFile(apkFile).use { zip ->
                val certEntry = zip.entries().toList().firstOrNull { entry ->
                    val upper = entry.name.uppercase(Locale.US)
                    upper.startsWith("META-INF/") &&
                        (upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"))
                } ?: return null

                val bytes = zip.getInputStream(certEntry).use { it.readBytes() }
                val cf = CertificateFactory.getInstance("X.509")
                val cert = cf.generateCertificates(ByteArrayInputStream(bytes))
                    .filterIsInstance<X509Certificate>()
                    .firstOrNull() ?: return null
                snapshotFromCertBytes(cert.encoded, 1, cert.subjectX500Principal?.name)
            }
        }.onFailure { err ->
            logger.w("Could not fallback-read META-INF certificate: %s", err.message)
        }.getOrNull()
    }

    private fun snapshotFromCertBytes(
        encoded: ByteArray,
        signerCount: Int,
        knownSubject: String? = null
    ): SignatureSnapshot {
        val sha1 = digestHex(encoded, "SHA-1")
        val sha256 = digestHex(encoded, "SHA-256")
        val subject = knownSubject ?: runCatching {
            val cf = CertificateFactory.getInstance("X.509")
            val x509 = cf.generateCertificate(ByteArrayInputStream(encoded)) as? X509Certificate
            x509?.subjectX500Principal?.name
        }.getOrNull()

        val matchesStandard = sha256.equals(STANDARD_SIGNING_SHA256, ignoreCase = true) ||
            sha1.equals(STANDARD_SIGNING_SHA1, ignoreCase = true)

        return SignatureSnapshot(
            sha1 = sha1,
            sha256 = sha256,
            subjectDn = subject,
            signerCount = signerCount,
            matchesStandardBuildCert = matchesStandard
        )
    }

    private fun digestHex(bytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString(":") { b -> String.format(Locale.US, "%02X", b) }
    }

    private fun getPackageInfoCompat(pm: PackageManager, packageName: String, flags: Int): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }

    private fun getPackageArchiveInfoCompat(
        pm: PackageManager,
        archiveFilePath: String,
        flags: Int
    ): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(archiveFilePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(archiveFilePath, flags)
        }
    }

    @SuppressLint("QueryPermissionsNeeded")
    private fun getInstalledPackagesCompat(pm: PackageManager, flags: Int): List<PackageInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
    }
}
