package com.example

import com.example.ui.screens.settings.SettingsRoute
import com.example.utils.BackupManager
import com.example.utils.DueReminderHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalBackupAndDueSmsUnitTest {

    @Test
    fun localBackupRetention_isSevenDaysAndAlertDependsOnlyOnDriveAndPending() {
        assertEquals(7, BackupManager.MAX_LOCAL_BACKUP_COPIES)
        assertEquals(7, BackupManager.MAX_DRIVE_BACKUP_DAYS)

        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = false, pendingCount = 0))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 1))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = false))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = true, backupState = com.example.utils.BackupState.PENDING_OFFLINE))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = true, backupState = com.example.utils.BackupState.FAILED))
        assertFalse(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = true, backupState = com.example.utils.BackupState.SUCCESS))

        val routeNames = SettingsRoute.entries.map { it.name }.toSet()
        assertFalse(routeNames.contains("FirebaseBackup"))
        assertFalse(routeNames.contains("GoogleAccount"))
        assertTrue(routeNames.contains("GoogleDrive"))
        assertTrue(routeNames.contains("LocalBackup"))
        assertTrue(routeNames.contains("ImportExport"))
    }

    @Test
    fun dueSmsPhoneNormalizationAndReminderMessage_workCorrectly() {
        assertEquals("9876543210", DueReminderHelper.normalizeSmsNumber("98765 43210"))
        assertEquals("+919876543210", DueReminderHelper.normalizeSmsNumber("+91 (98765)-43210"))
        assertEquals("", DueReminderHelper.normalizeSmsNumber("System Expense"))
        assertEquals("", DueReminderHelper.normalizeSmsNumber("123456789"))
        assertTrue(DueReminderHelper.hasValidPhoneNumber("9876543210"))
        assertFalse(DueReminderHelper.hasValidPhoneNumber(""))

        val now = 1_795_000_000_000L
        val endOfToday = DueReminderHelper.endOfTodayUtcMillis(now)
        assertTrue(DueReminderHelper.isEligibleForDueReminder(true, true, endOfToday, 250.0, now))
        assertFalse(DueReminderHelper.isEligibleForDueReminder(true, true, endOfToday, 0.0, now))

        val msg = DueReminderHelper.buildReminderMessage(
            customerName = "Ramesh",
            netBalance = 1250.0,
            dueDateMillis = endOfToday,
            businessName = "Patel Mart"
        )
        assertTrue(msg.contains("Ramesh"))
        assertTrue(msg.contains("₹1,250.00"))
        assertTrue(msg.contains("- Patel Mart"))
    }

    @Test
    fun backupLedgerSummary_countsCustomersTransactionsImagesAndNetBalanceAccurately() {
        val customers = listOf(
            com.example.data.CustomerEntity(
                id = 1L,
                name = "Ramesh Traders",
                mobileNumber = "9876543210",
                profilePhotoUri = "/tmp/c1_a.jpg|/tmp/c1_b.jpg"
            ),
            com.example.data.CustomerEntity(
                id = 2L,
                name = "Priya Kirana",
                mobileNumber = "9123456789",
                profilePhotoUri = null
            ),
            com.example.data.CustomerEntity(
                id = 3L,
                name = "Monthly Expenses (Deduction)",
                mobileNumber = "System Expense"
            )
        )
        val transactions = listOf(
            com.example.data.TransactionEntity(
                id = 10L,
                customerId = 1L,
                transactionType = "I_PAID",
                amount = 1500.0,
                attachmentPath = "/tmp/tx_10_1.jpg|/tmp/tx_10_2.jpg"
            ),
            com.example.data.TransactionEntity(
                id = 11L,
                customerId = 2L,
                transactionType = "I_RECEIVED",
                amount = 500.0,
                attachmentPath = "/tmp/tx_11.jpg"
            ),
            com.example.data.TransactionEntity(
                id = 12L,
                customerId = 3L,
                transactionType = "I_PAID",
                amount = 400.0
            )
        )
        val expenses = listOf(
            com.example.data.MonthlyExpenseEntity(
                id = 20L,
                monthYear = "2026-11",
                title = "Rent",
                category = "Rent",
                amount = 400.0,
                attachmentPath = "/tmp/exp_20.jpg"
            )
        )

        val summary = BackupManager.computeLedgerSummaryFromRecords(
            customers = customers,
            transactions = transactions,
            expenses = expenses,
            hasProfileAvatar = true
        )

        assertEquals(3, summary.customerCount)
        assertEquals(3, summary.transactionCount)
        // 1 profile avatar + 2 customer images + 3 transaction images + 1 expense image = 7
        assertEquals(7, summary.imageCount)
        // +1500 (to collect) - 500 (to pay) = +1000.0 (Deduction excluded from net balance)
        assertEquals(1000.0, summary.totalBalance, 0.001)
    }
}
