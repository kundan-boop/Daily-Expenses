package com.example.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AddToDrive
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MoneyOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Translate
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R
import com.example.ui.screens.Screen
import com.example.utils.BackupManager
import com.example.utils.BackupState
import com.example.utils.ThemeMode

// When you add or change a feature, update the features list and the FAQ.

sealed class FeatureNavigationTarget {
    data class TopLevelScreen(val screen: Screen) : FeatureNavigationTarget()
    data class SettingsDestination(val route: SettingsRoute) : FeatureNavigationTarget()
}

data class FaqEntry(
    val id: String,
    @param:StringRes val questionRes: Int,
    @param:StringRes val answerRes: Int
)

data class FaqCategory(
    val id: String,
    @param:StringRes val titleRes: Int,
    val items: List<FaqEntry>
)

enum class FeatureGroup(@param:StringRes val titleRes: Int) {
    LEDGER_CUSTOMERS(R.string.feat_group_ledger),
    INSIGHTS_REPORTS(R.string.feat_group_analytics),
    PDF_IMPORTS(R.string.feat_group_pdf),
    BACKUP_RECOVERY(R.string.feat_group_backup),
    SECURITY_PRIVACY(R.string.feat_group_security),
    APPEARANCE_TOOLS(R.string.feat_group_customization)
}

enum class BadgeTone {
    POSITIVE,
    INFO,
    WARNING,
    NEUTRAL
}

data class FeatureLiveStatusBadge(
    val text: String,
    val tone: BadgeTone
)

data class FeatureLiveStatusSnapshot(
    val appLockProtected: Boolean = false,
    val encryptionConfigured: Boolean = false,
    val googleDriveConnected: Boolean = false,
    val driveBackupState: BackupState = BackupState.NOT_CONFIGURED,
    val notificationsEnabled: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val language: String = "English",
    val customersCount: Int = 0
)

data class AppFeatureItem(
    val id: String,
    val group: FeatureGroup,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descriptionRes: Int,
    @param:StringRes val locationRes: Int,
    val icon: ImageVector,
    val target: FeatureNavigationTarget,
    val linkedFaqIds: List<String>,
    val statusBadge: (FeatureLiveStatusSnapshot) -> FeatureLiveStatusBadge? = { null }
)

object AppCatalogAndFaqData {

    val faqCategories: List<FaqCategory> = listOf(
        FaqCategory(
            id = "cat_getting_started",
            titleRes = R.string.faq_cat_getting_started,
            items = listOf(
                FaqEntry("faq_gs_start", R.string.faq_q_gs_start, R.string.faq_a_gs_start),
                FaqEntry("faq_gs_welcome", R.string.faq_q_gs_welcome, R.string.faq_a_gs_welcome)
            )
        ),
        FaqCategory(
            id = "cat_customers",
            titleRes = R.string.faq_cat_customers,
            items = listOf(
                FaqEntry("faq_cust_manage", R.string.faq_q_cust_manage, R.string.faq_a_cust_manage),
                FaqEntry("faq_cust_delete", R.string.faq_q_cust_delete, R.string.faq_a_cust_delete),
                FaqEntry("faq_cust_deduction", R.string.faq_q_cust_deduction, R.string.faq_a_cust_deduction)
            )
        ),
        FaqCategory(
            id = "cat_entries",
            titleRes = R.string.faq_cat_entries,
            items = listOf(
                FaqEntry("faq_tx_add", R.string.faq_q_tx_add, R.string.faq_a_tx_add),
                FaqEntry("faq_tx_edit", R.string.faq_q_tx_edit, R.string.faq_a_tx_edit)
            )
        ),
        FaqCategory(
            id = "cat_running_total",
            titleRes = R.string.faq_cat_running_total,
            items = listOf(
                FaqEntry("faq_rt_how", R.string.faq_q_rt_how, R.string.faq_a_rt_how)
            )
        ),
        FaqCategory(
            id = "cat_search",
            titleRes = R.string.faq_cat_search,
            items = listOf(
                FaqEntry("faq_search_how", R.string.faq_q_search_how, R.string.faq_a_search_how)
            )
        ),
        FaqCategory(
            id = "cat_due_dates",
            titleRes = R.string.faq_cat_due_dates,
            items = listOf(
                FaqEntry("faq_due_how", R.string.faq_q_due_how, R.string.faq_a_due_how)
            )
        ),
        FaqCategory(
            id = "cat_images",
            titleRes = R.string.faq_cat_images,
            items = listOf(
                FaqEntry("faq_img_gallery", R.string.faq_q_img_gallery, R.string.faq_a_img_gallery)
            )
        ),
        FaqCategory(
            id = "cat_summary",
            titleRes = R.string.faq_cat_summary,
            items = listOf(
                FaqEntry("faq_sum_graphs", R.string.faq_q_sum_graphs, R.string.faq_a_sum_graphs)
            )
        ),
        FaqCategory(
            id = "cat_pdf",
            titleRes = R.string.faq_cat_pdf,
            items = listOf(
                FaqEntry("faq_pdf_import", R.string.faq_q_pdf_import, R.string.faq_a_pdf_import),
                FaqEntry("faq_pdf_duplicates", R.string.faq_q_pdf_duplicates, R.string.faq_a_pdf_duplicates),
                FaqEntry("faq_pdf_export", R.string.faq_q_pdf_export, R.string.faq_a_pdf_export)
            )
        ),
        FaqCategory(
            id = "cat_backup",
            titleRes = R.string.faq_cat_backup,
            items = listOf(
                FaqEntry("faq_backup_how", R.string.faq_q_backup_how, R.string.faq_a_backup_how),
                FaqEntry("faq_backup_what", R.string.faq_q_backup_what, R.string.faq_a_backup_what)
            )
        ),
        FaqCategory(
            id = "cat_restore",
            titleRes = R.string.faq_cat_restore,
            items = listOf(
                FaqEntry("faq_restore_lost", R.string.faq_q_restore_lost, R.string.faq_a_restore_lost),
                FaqEntry("faq_restore_old", R.string.faq_q_restore_old, R.string.faq_a_restore_old)
            )
        ),
        FaqCategory(
            id = "cat_security_2fa",
            titleRes = R.string.faq_cat_security_2fa,
            items = listOf(
                FaqEntry("faq_sec_2fa", R.string.faq_q_sec_2fa, R.string.faq_a_sec_2fa),
                FaqEntry("faq_sec_forgot_pin", R.string.faq_q_sec_forgot_pin, R.string.faq_a_sec_forgot_pin)
            )
        ),
        FaqCategory(
            id = "cat_app_lock",
            titleRes = R.string.faq_cat_app_lock,
            items = listOf(
                FaqEntry("faq_lock_how", R.string.faq_q_lock_how, R.string.faq_a_lock_how)
            )
        ),
        FaqCategory(
            id = "cat_profile",
            titleRes = R.string.faq_cat_profile,
            items = listOf(
                FaqEntry("faq_profile_edit", R.string.faq_q_profile_edit, R.string.faq_a_profile_edit)
            )
        ),
        FaqCategory(
            id = "cat_settings",
            titleRes = R.string.faq_cat_settings,
            items = listOf(
                FaqEntry("faq_settings_prefs", R.string.faq_q_settings_prefs, R.string.faq_a_settings_prefs)
            )
        ),
        FaqCategory(
            id = "cat_speed",
            titleRes = R.string.faq_cat_speed,
            items = listOf(
                FaqEntry("faq_speed_scale", R.string.faq_q_speed_scale, R.string.faq_a_speed_scale)
            )
        ),
        FaqCategory(
            id = "cat_updating",
            titleRes = R.string.faq_cat_updating,
            items = listOf(
                FaqEntry("faq_update_safe", R.string.faq_q_update_safe, R.string.faq_a_update_safe)
            )
        ),
        FaqCategory(
            id = "cat_troubleshooting",
            titleRes = R.string.faq_cat_troubleshooting,
            items = listOf(
                FaqEntry("faq_trouble_missing", R.string.faq_q_trouble_missing, R.string.faq_a_trouble_missing),
                FaqEntry("faq_trouble_recovery", R.string.faq_q_trouble_recovery, R.string.faq_a_trouble_recovery)
            )
        )
    )

    val features: List<AppFeatureItem> = listOf(
        AppFeatureItem(
            id = "feat_home_dashboard",
            group = FeatureGroup.LEDGER_CUSTOMERS,
            titleRes = R.string.feat_dashboard_title,
            descriptionRes = R.string.feat_dashboard_desc,
            locationRes = R.string.feat_dashboard_where,
            icon = Icons.Default.Dashboard,
            target = FeatureNavigationTarget.TopLevelScreen(Screen.HomeDashboard),
            linkedFaqIds = listOf("faq_gs_start", "faq_search_how")
        ),
        AppFeatureItem(
            id = "feat_customers",
            group = FeatureGroup.LEDGER_CUSTOMERS,
            titleRes = R.string.feat_customers_title,
            descriptionRes = R.string.feat_customers_desc,
            locationRes = R.string.feat_customers_where,
            icon = Icons.Default.Groups,
            target = FeatureNavigationTarget.TopLevelScreen(Screen.Dashboard),
            linkedFaqIds = listOf("faq_cust_manage", "faq_rt_how", "faq_speed_scale"),
            statusBadge = { snap ->
                FeatureLiveStatusBadge(
                    text = "${snap.customersCount} ACCOUNTS",
                    tone = BadgeTone.INFO
                )
            }
        ),
        AppFeatureItem(
            id = "feat_monthly_expenses",
            group = FeatureGroup.LEDGER_CUSTOMERS,
            titleRes = R.string.feat_expenses_title,
            descriptionRes = R.string.feat_expenses_desc,
            locationRes = R.string.feat_expenses_where,
            icon = Icons.AutoMirrored.Filled.ReceiptLong,
            target = FeatureNavigationTarget.TopLevelScreen(Screen.MonthlyExpenses),
            linkedFaqIds = listOf("faq_tx_edit")
        ),
        AppFeatureItem(
            id = "feat_deduction_accounts",
            group = FeatureGroup.LEDGER_CUSTOMERS,
            titleRes = R.string.feat_deduction_title,
            descriptionRes = R.string.feat_deduction_desc,
            locationRes = R.string.feat_deduction_where,
            icon = Icons.Default.MoneyOff,
            target = FeatureNavigationTarget.TopLevelScreen(Screen.Dashboard),
            linkedFaqIds = listOf("faq_cust_deduction", "faq_cust_manage", "faq_sum_graphs")
        ),
        AppFeatureItem(
            id = "feat_reports",
            group = FeatureGroup.INSIGHTS_REPORTS,
            titleRes = R.string.feat_reports_title,
            descriptionRes = R.string.feat_reports_desc,
            locationRes = R.string.feat_reports_where,
            icon = Icons.Default.BarChart,
            target = FeatureNavigationTarget.TopLevelScreen(Screen.Reports),
            linkedFaqIds = listOf("faq_sum_graphs")
        ),
        AppFeatureItem(
            id = "feat_summary",
            group = FeatureGroup.INSIGHTS_REPORTS,
            titleRes = R.string.feat_summary_title,
            descriptionRes = R.string.feat_summary_desc,
            locationRes = R.string.feat_summary_where,
            icon = Icons.Default.Assessment,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.Summary),
            linkedFaqIds = listOf("faq_sum_graphs", "faq_due_how")
        ),
        AppFeatureItem(
            id = "feat_pdf_tools",
            group = FeatureGroup.PDF_IMPORTS,
            titleRes = R.string.feat_pdf_title,
            descriptionRes = R.string.feat_pdf_desc,
            locationRes = R.string.feat_pdf_where,
            icon = Icons.Default.PictureAsPdf,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.ImportExport),
            linkedFaqIds = listOf("faq_pdf_import", "faq_pdf_duplicates", "faq_pdf_export", "faq_img_gallery")
        ),
        AppFeatureItem(
            id = "feat_google_drive",
            group = FeatureGroup.BACKUP_RECOVERY,
            titleRes = R.string.feat_drive_title,
            descriptionRes = R.string.feat_drive_desc,
            locationRes = R.string.feat_drive_where,
            icon = Icons.Default.AddToDrive,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.GoogleDrive),
            linkedFaqIds = listOf("faq_backup_how", "faq_restore_lost", "faq_trouble_missing"),
            statusBadge = { snap ->
                when {
                    !snap.googleDriveConnected -> FeatureLiveStatusBadge("NOT SET", BadgeTone.NEUTRAL)
                    snap.driveBackupState == BackupState.PENDING_OFFLINE -> FeatureLiveStatusBadge("PENDING", BadgeTone.WARNING)
                    snap.driveBackupState == BackupState.FAILED -> FeatureLiveStatusBadge("RETRY", BadgeTone.WARNING)
                    snap.encryptionConfigured -> FeatureLiveStatusBadge("ENCRYPTED", BadgeTone.POSITIVE)
                    else -> FeatureLiveStatusBadge("ACTIVE", BadgeTone.INFO)
                }
            }
        ),
        AppFeatureItem(
            id = "feat_local_backup",
            group = FeatureGroup.BACKUP_RECOVERY,
            titleRes = R.string.feat_local_backup_title,
            descriptionRes = R.string.feat_local_backup_desc,
            locationRes = R.string.feat_local_backup_where,
            icon = Icons.Default.Backup,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.LocalBackup),
            linkedFaqIds = listOf("faq_backup_how", "faq_backup_what", "faq_restore_old", "faq_update_safe"),
            statusBadge = {
                FeatureLiveStatusBadge(
                    text = "${BackupManager.MAX_LOCAL_BACKUP_COPIES}-DAY",
                    tone = BadgeTone.POSITIVE
                )
            }
        ),
        AppFeatureItem(
            id = "feat_security_lock",
            group = FeatureGroup.SECURITY_PRIVACY,
            titleRes = R.string.feat_security_lock_title,
            descriptionRes = R.string.feat_security_lock_desc,
            locationRes = R.string.feat_security_lock_where,
            icon = Icons.Default.Security,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.SecurityLock),
            linkedFaqIds = listOf("faq_sec_2fa", "faq_sec_forgot_pin", "faq_lock_how", "faq_gs_welcome"),
            statusBadge = { snap ->
                val protected = snap.appLockProtected || snap.encryptionConfigured
                FeatureLiveStatusBadge(
                    text = if (protected) "ON" else "OFF",
                    tone = if (protected) BadgeTone.POSITIVE else BadgeTone.NEUTRAL
                )
            }
        ),
        AppFeatureItem(
            id = "feat_notifications",
            group = FeatureGroup.APPEARANCE_TOOLS,
            titleRes = R.string.feat_notifications_title,
            descriptionRes = R.string.feat_notifications_desc,
            locationRes = R.string.feat_notifications_where,
            icon = Icons.Default.NotificationsActive,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.Notifications),
            linkedFaqIds = listOf("faq_due_how"),
            statusBadge = { snap ->
                FeatureLiveStatusBadge(
                    text = if (snap.notificationsEnabled) "ON" else "OFF",
                    tone = if (snap.notificationsEnabled) BadgeTone.POSITIVE else BadgeTone.NEUTRAL
                )
            }
        ),
        AppFeatureItem(
            id = "feat_profile",
            group = FeatureGroup.APPEARANCE_TOOLS,
            titleRes = R.string.feat_profile_title,
            descriptionRes = R.string.feat_profile_desc,
            locationRes = R.string.feat_profile_where,
            icon = Icons.Default.Person,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.Profile),
            linkedFaqIds = listOf("faq_profile_edit")
        ),
        AppFeatureItem(
            id = "feat_theme",
            group = FeatureGroup.APPEARANCE_TOOLS,
            titleRes = R.string.feat_theme_title,
            descriptionRes = R.string.feat_theme_desc,
            locationRes = R.string.feat_theme_where,
            icon = Icons.Default.DarkMode,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.ThemeAppearance),
            linkedFaqIds = listOf("faq_settings_prefs"),
            statusBadge = { snap ->
                FeatureLiveStatusBadge(
                    text = snap.themeMode.name,
                    tone = BadgeTone.INFO
                )
            }
        ),
        AppFeatureItem(
            id = "feat_language",
            group = FeatureGroup.APPEARANCE_TOOLS,
            titleRes = R.string.feat_language_title,
            descriptionRes = R.string.feat_language_desc,
            locationRes = R.string.feat_language_where,
            icon = Icons.Default.Translate,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.Language),
            linkedFaqIds = listOf("faq_settings_prefs"),
            statusBadge = { snap ->
                FeatureLiveStatusBadge(
                    text = snap.language.uppercase(),
                    tone = BadgeTone.INFO
                )
            }
        ),
        AppFeatureItem(
            id = "feat_share",
            group = FeatureGroup.APPEARANCE_TOOLS,
            titleRes = R.string.feat_share_title,
            descriptionRes = R.string.feat_share_desc,
            locationRes = R.string.feat_share_where,
            icon = Icons.Default.Share,
            target = FeatureNavigationTarget.SettingsDestination(SettingsRoute.Share),
            linkedFaqIds = listOf("faq_settings_prefs", "faq_trouble_recovery")
        )
    )

    fun allFaqIds(): Set<String> = faqCategories.flatMap { cat -> cat.items.map { it.id } }.toSet()
}
