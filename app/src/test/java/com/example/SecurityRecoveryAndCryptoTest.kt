package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.CustomerEntity
import com.example.data.MonthlyExpenseEntity
import com.example.data.TransactionEntity
import com.example.security.DriveBackupMetadata
import com.example.security.DriveCloudError
import com.example.security.DriveCloudTransport
import com.example.security.EncryptedBackupCodec
import com.example.security.GoogleDriveCloudClient
import com.example.security.Pbkdf2Sha256
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.utils.AppPreferencesManager
import com.example.utils.BackupManager
import com.example.utils.ThemeMode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityRecoveryAndCryptoTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        clearAllAppState()
        SecurityVault.init(app)
        AppPreferencesManager.init(app)
        db = AppDatabase.getDatabase(app)
    }

    @After
    fun tearDown() {
        GoogleDriveCloudClient.transport = com.example.security.OkHttpGoogleDriveTransport()
        clearAllAppState()
    }

    private fun clearAllAppState() {
        val database = AppDatabase.getDatabase(app)
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            database.clearAllTables()
        }
        listOf(
            "user_prefs",
            "backup_prefs",
            "app_settings_prefs",
            "db_safety_prefs",
            "security_recovery_prefs"
        ).forEach { name ->
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        File(app.filesDir, "daily_backups").deleteRecursively()
        File(app.filesDir, "attachments").deleteRecursively()
        File(app.filesDir, "profile_photos").deleteRecursively()
        File(app.filesDir, "user_profile_avatar.jpg").delete()
        SecurityVault.reloadFromPrefs(app)
    }

    private fun createTinyJpeg(subDir: String, fileName: String, color: Int): String {
        val dir = File(app.filesDir, subDir).apply { mkdirs() }
        val file = File(dir, fileName)
        val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        }
        bmp.recycle()
        return file.absolutePath
    }

    @Test
    fun encryptedBackupAndAtomicRecovery_500CustomersWithImages_passphraseAndRecoveryCode() {
        runBlocking {
        // 1. Configure profile, settings, Google account & 2FA protection
        val authVm = AuthViewModel(app)
        authVm.applyRestoredProfile(
            name = "Arjun Trader",
            businessName = "Arjun Wholesale Mart",
            phone = "9898989898",
            email = "owner.store@gmail.com",
            profileImagePath = createTinyJpeg("profile_photos", "owner_avatar.jpg", Color.BLUE)
        )
        AppPreferencesManager.setThemeMode(app, ThemeMode.DARK)
        AppPreferencesManager.setLanguage(app, "hi")
        SecurityVault.setAutoLockTimeoutSeconds(app, 300L)
        SecurityVault.setHideRecentsPreview(app, true)
        SecurityVault.setBlockScreenshots(app, false)
        SecurityVault.setGoogleAccountState(
            context = app,
            email = "owner.store@gmail.com",
            displayName = "Arjun Trader",
            photoUrl = null,
            driveAuthorized = true
        )

        val passphrase = "Strong!Ledger#Pass99"
        val recoveryCode = SecurityVault.generateRecoveryCode()
        SecurityVault.configureProtection(
            context = app,
            passphrase = passphrase,
            recoveryCodeFormatted = recoveryCode,
            isNumericPinMode = false,
            iterations = 10_000
        )

        // 2. Seed 500 customers, 2,500 transactions, expenses, and image files
        val custPhotoPath = createTinyJpeg("profile_photos", "cust_sample.jpg", Color.GREEN)
        val txReceiptPath = createTinyJpeg("attachments", "tx_receipt.jpg", Color.RED)
        val expReceiptPath = createTinyJpeg("attachments", "exp_receipt.jpg", Color.YELLOW)

        val custIds = mutableListOf<Long>()
        val now = 1_760_000_000_000L
        for (i in 1..500) {
            val id = db.customerDao().insertCustomer(
                CustomerEntity(
                    name = "SecretCustomer%04d".format(i),
                    mobileNumber = "90000%05d".format(i),
                    address = "Market Lane $i",
                    email = "cust$i@example.com",
                    notes = "Account #$i",
                    profilePhotoUri = if (i <= 5) custPhotoPath else null,
                    createdTimestamp = now - i * 1000L,
                    lastUpdatedTimestamp = now
                )
            )
            custIds.add(id)
        }
        val txs = ArrayList<TransactionEntity>(2500)
        for ((idx, cid) in custIds.withIndex()) {
            for (k in 0 until 5) {
                txs.add(
                    TransactionEntity(
                        customerId = cid,
                        transactionType = if (k % 2 == 0) "I_PAID" else "I_RECEIVED",
                        amount = 100.0 + idx + k,
                        dateTimestamp = now - (k * 60_000L),
                        comment = "Batch entry $idx-$k",
                        category = "Goods",
                        attachmentPath = if (idx < 5 && k == 0) txReceiptPath else null
                    )
                )
            }
        }
        db.transactionDao().insertTransactions(txs)
        db.monthlyExpenseDao().insertExpense(
            MonthlyExpenseEntity(
                monthYear = "2026-11",
                title = "Shop Rent",
                category = "Rent",
                amount = 15000.0,
                dateTimestamp = now,
                attachmentPath = expReceiptPath
            )
        )

        // 3. Export encrypted backup and verify no plaintext secrets leak
        val encryptedFile = File(app.cacheDir, "s9_500_enc_backup.json")
        val runtime = Runtime.getRuntime()
        val beforeHeap = runtime.totalMemory() - runtime.freeMemory()
        val exportStartNs = System.nanoTime()
        val exportSummary = BackupManager.exportBackupToFileSmart(
            context = app,
            targetFile = encryptedFile,
            encryptIfConfigured = true,
            trackProgress = false
        )
        val exportMs = (System.nanoTime() - exportStartNs) / 1_000_000L
        val afterExportHeap = runtime.totalMemory() - runtime.freeMemory()

        assertNotNull(exportSummary)
        assertEquals(500, exportSummary!!.customerCount)
        assertEquals(2500, exportSummary.transactionCount)
        assertTrue(exportSummary.imageCount >= 11) // 1 avatar + 5 cust + 5 tx + 1 exp = 12
        assertTrue(encryptedFile.exists() && encryptedFile.length() > 0L)

        val rawFileText = encryptedFile.readText(Charsets.UTF_8)
        assertTrue("Header must start with LEDGER_ENC_V1", rawFileText.startsWith(EncryptedBackupCodec.MAGIC_HEADER))
        assertFalse("Passphrase must NOT appear in backup", rawFileText.contains(passphrase))
        assertFalse("Recovery code must NOT appear in backup", rawFileText.contains(recoveryCode))
        assertFalse("Customer names must NOT appear in plaintext", rawFileText.contains("SecretCustomer0499"))
        assertFalse("Store name must NOT appear in plaintext", rawFileText.contains("Arjun Wholesale Mart"))

        // 4. Simulate lost phone / clean reinstall (wipe DB, prefs, images; sign in with same Google account)
        clearAllAppState()
        SecurityVault.setGoogleAccountState(
            context = app,
            email = "owner.store@gmail.com",
            displayName = "Arjun Trader",
            photoUrl = null,
            driveAuthorized = true
        )
        assertEquals(0, db.customerDao().getCustomerCountDirect())
        assertEquals(0, db.transactionDao().getTransactionCountDirect())

        // 5. Atomic restore via PASSPHRASE
        val restoreStartNs = System.nanoTime()
        val passOutcome = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = encryptedFile,
            secret = passphrase,
            unlockMode = EncryptedBackupCodec.UnlockMode.PASSPHRASE,
            replaceExistingData = true,
            allowAccountMismatch = false,
            sourceLabel = "S9 Passphrase Test",
            trackProgress = false
        )
        val restoreMs = (System.nanoTime() - restoreStartNs) / 1_000_000L

        assertTrue("Expected Success outcome, got $passOutcome", passOutcome is BackupManager.AtomicRestoreOutcome.Success)
        val successPass = passOutcome as BackupManager.AtomicRestoreOutcome.Success
        assertEquals(500, successPass.customerCount)
        assertEquals(2500, successPass.transactionCount)
        assertEquals(1, successPass.expenseCount)
        assertTrue(successPass.wasEncrypted)
        assertEquals(500, db.customerDao().getCustomerCountDirect())
        assertEquals(2500, db.transactionDao().getTransactionCountDirect())

        val restoredUserPrefs = app.getSharedPreferences("user_prefs", Context.MODE_PRIVATE)
        assertEquals("Arjun Trader", restoredUserPrefs.getString("user_name", ""))
        assertEquals("Arjun Wholesale Mart", restoredUserPrefs.getString("business_name", ""))
        assertEquals(ThemeMode.DARK, AppPreferencesManager.themeModeFlow.value)
        assertEquals("hi", AppPreferencesManager.languageFlow.value)
        assertEquals(300L, SecurityVault.autoLockTimeoutSecondsFlow.value)
        assertTrue(SecurityVault.hideRecentsPreviewFlow.value)
        assertFalse(SecurityVault.blockScreenshotsFlow.value)

        // Verify restored images exist and are non-empty
        val restoredCustWithPhoto = db.customerDao().getCustomersChunk(0L, 10).first { !it.profilePhotoUri.isNullOrBlank() }
        assertTrue(File(restoredCustWithPhoto.profilePhotoUri!!).exists())

        println("S9 BENCHMARK (500 customers / 2500 tx / 12 images): export=${exportMs}ms, restore=${restoreMs}ms, heapDelta=${(afterExportHeap - beforeHeap) / 1024}KB")

        // 6. Wipe again and restore via 24-CHAR RECOVERY CODE (without dashes & mixed case)
        clearAllAppState()
        SecurityVault.setGoogleAccountState(
            context = app,
            email = "owner.store@gmail.com",
            displayName = "Arjun Trader",
            photoUrl = null,
            driveAuthorized = true
        )
        val recoveryOutcome = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = encryptedFile,
            secret = recoveryCode.replace("-", "").lowercase(),
            unlockMode = EncryptedBackupCodec.UnlockMode.RECOVERY_CODE,
            replaceExistingData = true,
            allowAccountMismatch = false,
            sourceLabel = "S9 Recovery Code Test",
            trackProgress = false
        )
        assertTrue("Expected recovery-code restore Success, got $recoveryOutcome", recoveryOutcome is BackupManager.AtomicRestoreOutcome.Success)
        assertEquals(500, db.customerDao().getCustomerCountDirect())
        assertEquals(2500, db.transactionDao().getTransactionCountDirect())

        encryptedFile.delete()
        }
    }

    @Test
    fun failureCases_wrongPassphraseHardLock_corruptedFile_wrongAccount_offlineAndQuota() {
        runBlocking {
        // Seed live data that must survive failed restore attempts untouched
        val keepId = db.customerDao().insertCustomer(
            CustomerEntity(name = "Existing Safe Customer", mobileNumber = "9111111111")
        )
        db.transactionDao().insertTransaction(
            TransactionEntity(customerId = keepId, transactionType = "I_PAID", amount = 500.0, comment = "Safe entry")
        )

        SecurityVault.setGoogleAccountState(app, "real@gmail.com", "Real User", null, true)
        val pass = "ValidPass!2026"
        val code = SecurityVault.generateRecoveryCode()
        SecurityVault.configureProtection(app, pass, code, isNumericPinMode = false, iterations = 10_000)

        val encFile = File(app.cacheDir, "s9_failure_test.json")
        BackupManager.exportBackupToFileSmart(app, encFile, encryptIfConfigured = true)

        // 1. Account mismatch check
        SecurityVault.setGoogleAccountState(app, "other.user@gmail.com", "Other User", null, true)
        val mismatchRes = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = encFile,
            secret = pass,
            unlockMode = EncryptedBackupCodec.UnlockMode.PASSPHRASE,
            allowAccountMismatch = false
        )
        assertTrue("Expected AccountMismatch, got $mismatchRes", mismatchRes is BackupManager.AtomicRestoreOutcome.AccountMismatch)
        assertEquals(1, db.customerDao().getCustomerCountDirect())

        // Switch back to right account
        SecurityVault.setGoogleAccountState(app, "real@gmail.com", "Real User", null, true)

        // 2. Corrupted ciphertext (bit flip inside encrypted stream) preserves live DB cleanly
        val corruptedFile = File(app.cacheDir, "s9_corrupted.json")
        val bytes = encFile.readBytes()
        bytes[bytes.size - 25] = (bytes[bytes.size - 25].toInt() xor 0xFF).toByte()
        corruptedFile.writeBytes(bytes)
        val corruptRes = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = corruptedFile,
            secret = pass,
            unlockMode = EncryptedBackupCodec.UnlockMode.PASSPHRASE,
            replaceExistingData = true
        )
        assertTrue("Corrupted ciphertext must fail cleanly", corruptRes is BackupManager.AtomicRestoreOutcome.Failure)
        assertEquals("Live DB must stay intact after corrupted restore", 1, db.customerDao().getCustomerCountDirect())
        assertEquals(1, db.transactionDao().getTransactionCountDirect())

        // 3. Truncated download preserves live DB cleanly
        val truncatedFile = File(app.cacheDir, "s9_truncated.json")
        truncatedFile.writeBytes(encFile.readBytes().copyOfRange(0, (encFile.length() * 0.6).toInt()))
        val truncRes = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = truncatedFile,
            secret = pass,
            unlockMode = EncryptedBackupCodec.UnlockMode.PASSPHRASE,
            replaceExistingData = true
        )
        assertTrue("Truncated stream must fail cleanly", truncRes is BackupManager.AtomicRestoreOutcome.Failure)
        assertEquals("Live DB must stay intact after truncated restore", 1, db.customerDao().getCustomerCountDirect())

        // 4. Brute-force backoff + persisted 10-attempt 15-min hard lock
        SecurityVault.resetBruteForceState(app)
        var t = 1_000_000L
        for (attempt in 1..SecurityVault.HARD_LOCK_MAX_FAILURES) {
            val status = SecurityVault.recordVerificationAttempt(app, success = false, nowMillis = t)
            t += 120_000L
            if (attempt < SecurityVault.HARD_LOCK_MAX_FAILURES) {
                assertFalse(status.isHardLocked(t))
            } else {
                assertTrue("10th failure must engage 15-min hard lock", status.isHardLocked(t - 110_000L))
            }
        }
        // Simulate process restart: reload from SharedPreferences
        SecurityVault.reloadFromPrefs(app)
        val reloadedStatus = SecurityVault.getBruteForceStatus(app)
        assertEquals(SecurityVault.HARD_LOCK_MAX_FAILURES, reloadedStatus.failedAttempts)
        assertTrue(reloadedStatus.hardLockUntilMillis > 0L)
        // Even with valid credentials during hard lock window, verifyPassphrase rejects immediately
        assertFalse(SecurityVault.verifyPassphrase(app, pass, nowMillis = reloadedStatus.hardLockUntilMillis - 5_000L))

        // 5. Fake DriveCloudTransport offline / quota full / interrupted download errors
        SecurityVault.saveAccessToken(app, "fake-access-token")
        GoogleDriveCloudClient.transport = object : DriveCloudTransport {
            override suspend fun testConnection(accessToken: String) = Result.failure<String>(DriveCloudError.Offline())
            override suspend fun listBackups(accessToken: String) = Result.failure<List<DriveBackupMetadata>>(DriveCloudError.Offline())
            override suspend fun uploadBackup(accessToken: String, fileName: String, sourceFile: File, metadataProps: Map<String, String>) =
                Result.failure<DriveBackupMetadata>(DriveCloudError.StorageQuotaExceeded())
            override suspend fun downloadBackupToFile(accessToken: String, fileId: String, destFile: File) =
                Result.failure<File>(DriveCloudError.NetworkInterrupted("Connection reset"))
            override suspend fun deleteFile(accessToken: String, fileId: String) = Result.failure<Unit>(DriveCloudError.Offline())
        }
        assertTrue(GoogleDriveCloudClient.listCloudBackups(app).exceptionOrNull() is DriveCloudError.Offline)
        assertTrue(
            GoogleDriveCloudClient.uploadVerifiedBackupAndPrune(app, "b.json", encFile, emptyMap()).exceptionOrNull() is DriveCloudError.StorageQuotaExceeded
        )
        assertTrue(
            GoogleDriveCloudClient.downloadCloudBackupToFile(app, "id1", File(app.cacheDir, "dl.tmp")).exceptionOrNull() is DriveCloudError.NetworkInterrupted
        )

        encFile.delete()
        corruptedFile.delete()
        truncatedFile.delete()
        }
    }

    @Test
    fun recoveryCodeRotation_invalidatesOldCode_andWeakPassphraseDetected() {
        runBlocking {
        SecurityVault.setGoogleAccountState(app, "merchant.shop@gmail.com", "Merchant", null, true)

        assertTrue(SecurityVault.validatePassphraseStrength("123456", true).isWeak)
        assertTrue(SecurityVault.validatePassphraseStrength("password", false).isWeak)
        assertTrue(SecurityVault.validatePassphraseStrength("merchant99", false, accountEmail = "merchant.shop@gmail.com").isWeak)
        assertFalse(SecurityVault.validatePassphraseStrength("12345", true).isValid)

        val pass = "Cedar#River#882"
        val oldCode = SecurityVault.generateRecoveryCode()
        SecurityVault.configureProtection(app, pass, oldCode, isNumericPinMode = false, iterations = 10_000)

        val newCode = SecurityVault.rotateRecoveryCode(app, pass)
        assertNotNull(newCode)
        assertTrue(oldCode != newCode)

        db.customerDao().insertCustomer(CustomerEntity(name = "Rotation Customer", mobileNumber = "9222222222"))
        val encFile = File(app.cacheDir, "s9_rotated.json")
        BackupManager.exportBackupToFileSmart(app, encFile, encryptIfConfigured = true)

        // Old recovery code MUST fail on new backup
        val oldFail = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = encFile,
            secret = oldCode,
            unlockMode = EncryptedBackupCodec.UnlockMode.RECOVERY_CODE,
            replaceExistingData = false
        )
        assertTrue("Old recovery code must fail after rotation", oldFail is BackupManager.AtomicRestoreOutcome.WrongCredentials)

        // Reset backoff after intentional wrong attempt, verify new code succeeds
        SecurityVault.resetBruteForceState(app)
        val newOk = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = encFile,
            secret = newCode!!,
            unlockMode = EncryptedBackupCodec.UnlockMode.RECOVERY_CODE,
            replaceExistingData = true
        )
        assertTrue("New recovery code must succeed, got $newOk", newOk is BackupManager.AtomicRestoreOutcome.Success)
        encFile.delete()
        }
    }

    @Test
    fun legacyUnencryptedBackupRestore_andOnboardingVsExistingUserCheck_andAutoLockTimeout() {
        runBlocking {
        // 1. Legacy v1.2 unencrypted backup JSON still restores cleanly
        val legacyFile = File(app.cacheDir, "legacy_v1_2.json")
        legacyFile.writeText(
            """
            {
              "userProfile": {
                "name": "Legacy Owner",
                "businessName": "Legacy Shop",
                "phone": "9888888888",
                "email": "legacy@shop.in"
              },
              "customers": [
                {"id": 7, "name": "Ramesh Legacy", "mobileNumber": "9777777777", "address": "Old Market"}
              ],
              "transactions": [
                {"id": 11, "customerId": 7, "transactionType": "I_PAID", "amount": 250.0, "dateTimestamp": 1700000000000, "comment": "Opening"}
              ]
            }
            """.trimIndent(),
            Charsets.UTF_8
        )
        val legacyRes = BackupManager.performAtomicRestoreFromFile(
            context = app,
            sourceFile = legacyFile,
            replaceExistingData = true
        )
        assertTrue(legacyRes is BackupManager.AtomicRestoreOutcome.Success)
        assertEquals(1, db.customerDao().getCustomerCountDirect())
        assertEquals(1, db.transactionDao().getTransactionCountDirect())
        legacyFile.delete()

        // 2. Existing non-empty DB automatically bypasses S1 onboarding
        val vmStore = androidx.lifecycle.ViewModelStore()
        try {
            val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            val vm = androidx.lifecycle.ViewModelProvider(vmStore, factory)[DailyExpenseViewModel::class.java]
            assertFalse(vm.isDatabaseEmptyDirect())
            vm.refreshDatabaseEmptyCheck()
            // Wait briefly for coroutine to finish setting onboardingCompleted = true
            var waited = 0
            while (vm.isDbEmptyOnStartup.value == null && waited < 40) {
                kotlinx.coroutines.delay(25)
                waited++
            }
            assertEquals(false, vm.isDbEmptyOnStartup.value)
            assertTrue("Existing users with data must bypass S1 onboarding", SecurityVault.isOnboardingCompleted(app))
        } finally {
            vmStore.clear()
        }

        // 3. Auto-lock timeout behavior: 60s timeout stays unlocked briefly, locks after elapsed time
        val authStore = androidx.lifecycle.ViewModelStore()
        try {
            val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            val authVm = androidx.lifecycle.ViewModelProvider(authStore, factory)[AuthViewModel::class.java]
            authVm.setBiometricLock(true)
            SecurityVault.setAutoLockTimeoutSeconds(app, 60L)
            authVm.onAppBackgrounded(nowMillis = 10_000L)
            authVm.onAppForegrounded(nowMillis = 20_000L)
            assertFalse("Should remain unlocked within 60s timeout", authVm.userProfile.value.isLocked)

            authVm.onAppBackgrounded(nowMillis = 10_000L)
            authVm.onAppForegrounded(nowMillis = 75_000L)
            assertTrue("Should lock after exceeding 60s timeout", authVm.userProfile.value.isLocked)
        } finally {
            authStore.clear()
        }
        }
    }
}
