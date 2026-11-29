package com.example

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ApplicationProvider
import com.example.utils.BackupManager
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupManagerTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("backup_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun testPerformDailyBackup_createsFileAndCleansOld() {
        val jsonSample = """{"version":1,"customers":[],"transactions":[]}"""

        val backupInfo = BackupManager.performDailyBackup(context, jsonSample)
        assertNotNull(backupInfo)
        assertTrue(backupInfo!!.fileName.startsWith("backup_"))
        assertTrue(backupInfo.fileName.endsWith(".json"))

        val backupsList = BackupManager.getDailyBackups(context)
        assertTrue(backupsList.isNotEmpty())
        assertEquals(backupInfo.fileName, backupsList.first().fileName)
    }

    @Test
    fun testMaxLocalBackupsRetention() {
        val backupDir = File(context.filesDir, "daily_backups")
        if (!backupDir.exists()) backupDir.mkdirs()

        // Create 10 dummy backup files
        for (i in 1..10) {
            val dayStr = if (i < 10) "0$i" else "$i"
            val dummyFile = File(backupDir, "backup_2026-08-$dayStr.json")
            dummyFile.writeText("""{"dummy":$i}""")
            dummyFile.setLastModified(1700000000000L + (i * 86400000L))
        }

        // Perform backup which triggers cleanup
        BackupManager.performDailyBackup(context, """{"trigger":true}""")

        val remainingFiles = backupDir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") } ?: emptyArray()
        assertEquals("Backups should retain up to MAX_LOCAL_BACKUP_COPIES (7) copies", BackupManager.MAX_LOCAL_BACKUP_COPIES, remainingFiles.size)
        assertEquals(7, BackupManager.MAX_LOCAL_BACKUP_COPIES)
    }

    @Test
    fun testSameDayOverwrite_doesNotDuplicateFiles() {
        val backupDir = File(context.filesDir, "daily_backups")
        if (!backupDir.exists()) backupDir.mkdirs()

        // Write first update today
        BackupManager.performDailyBackup(context, """{"edit":1}""")
        val countAfterFirst = backupDir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") }?.size ?: 0

        // Write second update today
        BackupManager.performDailyBackup(context, """{"edit":2}""")
        val countAfterSecond = backupDir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") }?.size ?: 0

        // Write third update today
        BackupManager.performDailyBackup(context, """{"edit":3}""")
        val countAfterThird = backupDir.listFiles { _, name -> name.startsWith("backup_") && name.endsWith(".json") }?.size ?: 0

        assertEquals("Same-day updates must overwrite in-place and not create duplicate files", countAfterFirst, countAfterSecond)
        assertEquals("Same-day updates must overwrite in-place and not create duplicate files", countAfterSecond, countAfterThird)
    }

    @Test
    fun testOfflineQueueStateTransitions() {
        assertFalse("Initially no pending drive backup", BackupManager.hasPendingDriveBackup(context))

        // Set pending when offline change occurs
        BackupManager.setPendingDriveBackup(context, true)
        assertTrue("Pending Drive backup should be true", BackupManager.hasPendingDriveBackup(context))
        assertTrue("isBackupNeededToday should be true when pending Drive backup exists", BackupManager.isBackupNeededToday(context))

        // Cleared once uploaded
        BackupManager.setPendingDriveBackup(context, false)
        assertFalse("Pending Drive backup should be cleared", BackupManager.hasPendingDriveBackup(context))
    }

    @Test
    fun testChangeTracking_markDataChangedAndMarkBackupCompleted() {
        assertFalse("Initially no unbacked changes should be present", BackupManager.hasUnbackedChanges(context))

        // Mutation occurs
        BackupManager.markDataChanged(context)
        assertTrue("hasUnbackedChanges should be true after mutation", BackupManager.hasUnbackedChanges(context))

        // Backup completed
        BackupManager.markBackupCompleted(context)
        assertFalse("hasUnbackedChanges should be false after backup completed", BackupManager.hasUnbackedChanges(context))
    }

    @Test
    fun testIsBackupNeededToday_withChanges() {
        // If backup was performed today and no changes, isBackupNeededToday should be false
        BackupManager.markBackupCompleted(context)
        assertFalse(BackupManager.isBackupNeededToday(context))

        // When a new change happens, isBackupNeededToday becomes true
        BackupManager.markDataChanged(context)
        assertTrue(BackupManager.isBackupNeededToday(context))
    }

    @Test
    fun testShouldShowBackupAlert_andPendingMutationsAndLastLocalTime() {
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = false, pendingCount = 0))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 2))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = false))
        assertTrue(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = true, backupState = com.example.utils.BackupState.PENDING_OFFLINE))
        assertFalse(BackupManager.shouldShowBackupAlert(driveConnected = true, pendingCount = 0, backupTaken = true, backupState = com.example.utils.BackupState.SUCCESS))

        BackupManager.clearPendingOfflineMutations(context)
        assertEquals(0, BackupManager.getPendingOfflineMutationsCount(context))
        BackupManager.incrementPendingOfflineMutations(context)
        BackupManager.incrementPendingOfflineMutations(context)
        assertEquals(2, BackupManager.getPendingOfflineMutationsCount(context))
        BackupManager.clearPendingOfflineMutations(context)
        assertEquals(0, BackupManager.getPendingOfflineMutationsCount(context))

        // Live pendingDriveBackupFlow reflects queued offline state and clears once synced
        BackupManager.setPendingDriveBackup(context, true)
        assertTrue(BackupManager.pendingDriveBackupFlow.value)
        BackupManager.setPendingDriveBackup(context, false)
        assertFalse(BackupManager.pendingDriveBackupFlow.value)

        BackupManager.performDailyBackup(context, """{"local":true}""")
        assertTrue(BackupManager.getLastLocalBackupTime(context) > 0L)
    }
}
